package com.talentlens.matching.infrastructure;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import co.elastic.clients.transport.rest5_client.low_level.Request;
import co.elastic.clients.transport.rest5_client.low_level.Response;
import co.elastic.clients.transport.rest5_client.low_level.ResponseException;
import co.elastic.clients.transport.rest5_client.low_level.Rest5Client;
import com.talentlens.matching.domain.CandidateProfile;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The Elasticsearch index of anonymized candidate profiles, one document per candidate. It answers
 * which words of a job description a resume contains, after stemming ("deployed" matches "deploying").
 */
@Component
public class CandidateIndex {

    static final String ALIAS = "candidate_profiles";
    /** Use a new name when the mapping changes; the index is then rebuilt from the database. */
    static final String INDEX = "candidate_profiles_v1";

    private static final int MAX_TERMS = 300;
    /** Words of address that every job description uses; the analyzer does not treat them as stop words. */
    private static final Set<String> FILLER = Set.of("we", "you", "your", "our", "us", "i", "my");
    private static final String DEFINITION = """
            {
              "aliases": {"candidate_profiles": {}},
              "settings": {"number_of_shards": 1, "number_of_replicas": 0, "index.analyze.max_token_count": 20000},
              "mappings": {
                "dynamic": "strict",
                "properties": {
                  "candidateId":           {"type": "keyword"},
                  "resumeId":              {"type": "keyword"},
                  "skills":                {"type": "keyword"},
                  "totalYearsExperience":  {"type": "float"},
                  "highestEducationLevel": {"type": "keyword"},
                  "jobTitles":             {"type": "text"},
                  "anonymizedText":        {"type": "text", "analyzer": "english"},
                  "parserVersion":         {"type": "keyword"},
                  "revision":              {"type": "long"}
                }
              }
            }
            """;

    private final Rest5Client client;
    private final JsonMapper json;

    public CandidateIndex(Rest5Client client, JsonMapper json) {
        this.client = client;
        this.json = json;
    }

    /** @return whether the index had to be created and is therefore empty */
    public boolean createIfMissing() {
        if (perform("HEAD", "/" + INDEX, Map.of(), null).status() == 200) {
            return false;
        }
        Result created = perform("PUT", "/" + INDEX, Map.of(), DEFINITION);
        if (created.status() == 400 && created.hasError("resource_already_exists_exception")) {
            return false;
        }
        created.requireSuccess();
        return true;
    }

    /** The highest revision in the index, or 0 when it is empty. */
    public long newestRevision() {
        Result result = perform("POST", "/" + ALIAS + "/_search", Map.of(), """
                {"size": 0, "aggs": {"newest": {"max": {"field": "revision"}}}}""");
        result.requireSuccess();
        return (long) result.body().get("aggregations").get("newest").path("value").asDouble(0);
    }

    public void drop() {
        perform("DELETE", "/" + INDEX, Map.of(), null).requireSuccess();
    }

    /** Returns once the document is searchable. Does nothing when a newer revision is already stored. */
    public void save(CandidateProfile candidate, long revision) {
        Map<String, Object> document = new LinkedHashMap<>();
        document.put("candidateId", candidate.candidateId());
        document.put("resumeId", candidate.resumeId());
        document.put("skills", candidate.skills());
        document.put("totalYearsExperience", candidate.totalYearsExperience());
        document.put("highestEducationLevel", candidate.highestEducationLevel());
        document.put("jobTitles", candidate.jobTitles());
        document.put("anonymizedText", candidate.anonymizedText());
        document.put("parserVersion", candidate.parserVersion());
        document.put("revision", revision);
        // require_alias: without it, a write to a missing index would create one with guessed field types.
        Map<String, String> parameters = new HashMap<>(version(revision));
        parameters.put("require_alias", "true");
        Result result = perform("PUT", document(candidate.candidateId()), parameters, json.writeValueAsString(document));
        if (result.status() != 409) {
            result.requireSuccess();
        }
    }

    public void delete(UUID candidateId, long revision) {
        // A versioned delete on a missing index would create one under the alias's name and block the real one.
        if (perform("HEAD", "/_alias/" + ALIAS, Map.of(), null).status() == 404) {
            throw new IndexMissingException();
        }
        Result result = perform("DELETE", document(candidateId), version(revision), null);
        if (result.status() != 409 && !(result.status() == 404 && !result.isIndexMissing())) {
            result.requireSuccess();
        }
    }

    /** The distinct words that matter in a text: stemmed, without stop words, filler and plain numbers. */
    public List<String> keyTerms(String text) {
        Result result = perform("POST", "/" + ALIAS + "/_analyze", Map.of(),
                json.writeValueAsString(Map.of("field", "anonymizedText", "text", text)));
        result.requireSuccess();
        return result.body().get("tokens").valueStream().map(token -> token.get("token").asString())
                .filter(token -> token.codePoints().anyMatch(Character::isLetter) && !FILLER.contains(token))
                .distinct().limit(MAX_TERMS).toList();
    }

    /**
     * Counts how many of the terms each resume contains. Every term adds exactly 1 to the search score, so
     * unlike the usual relevance score the number does not depend on what else is in the index.
     *
     * @return the count per candidate; candidates without a document are missing
     */
    public Map<UUID, Integer> countTerms(Collection<UUID> candidateIds, List<String> terms) {
        List<Map<String, Object>> clauses = terms.stream().<Map<String, Object>>map(term -> Map.of("constant_score",
                Map.of("filter", Map.of("term", Map.of("anonymizedText", term)), "boost", 1))).toList();
        Map<String, Object> query = Map.of("bool", Map.of(
                "filter", Map.of("ids", Map.of("values", candidateIds)),
                "should", clauses, "minimum_should_match", 0));
        Result result = perform("POST", "/" + ALIAS + "/_search", Map.of(),
                json.writeValueAsString(Map.of("size", candidateIds.size(), "_source", false, "query", query)));
        result.requireSuccess();
        Map<UUID, Integer> counts = new HashMap<>();
        for (JsonNode hit : result.body().get("hits").get("hits")) {
            counts.put(UUID.fromString(hit.get("_id").asString()), (int) Math.round(hit.get("_score").asDouble()));
        }
        return counts;
    }

    private static String document(UUID candidateId) {
        return "/" + ALIAS + "/_doc/" + candidateId;
    }

    private static Map<String, String> version(long revision) {
        return Map.of("version", Long.toString(revision), "version_type", "external_gte", "refresh", "true");
    }

    private Result perform(String method, String path, Map<String, String> parameters, String body) {
        Request request = new Request(method, path);
        request.addParameters(parameters);
        if (body != null) {
            request.setJsonEntity(body);
        }
        try {
            return read(client.performRequest(request));
        } catch (ResponseException ex) {
            return read(ex.getResponse());
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private Result read(Response response) {
        if (response.getEntity() == null) {
            return new Result(response.getStatusCode(), json.createObjectNode());
        }
        try (InputStream content = response.getEntity().getContent()) {
            return new Result(response.getStatusCode(), json.readTree(content));
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private record Result(int status, JsonNode body) {

        boolean hasError(String type) {
            return type.equals(body.path("error").path("type").asString(""));
        }

        boolean isIndexMissing() {
            return hasError("index_not_found_exception");
        }

        void requireSuccess() {
            if (isIndexMissing()) {
                throw new IndexMissingException();
            }
            if (status >= 300) {
                // The reason can quote the document, so only the error type is reported.
                throw new IllegalStateException("Elasticsearch answered " + status + " "
                        + body.path("error").path("type").asString(""));
            }
        }
    }

    /** The index was removed while the service was running. */
    public static class IndexMissingException extends RuntimeException {

        IndexMissingException() {
            super("The index " + ALIAS + " does not exist");
        }
    }
}
