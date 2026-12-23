"""Walks through TalentLens from job posting to hire, using invented people.

Run it with `docker compose run --rm demo`. It checks every answer and stops at the first wrong one, so
it also serves as the end-to-end test. Each run adds its own job and candidates. Standard library only.
"""

import base64
import io
import json
import os
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
import zipfile

GATEWAY = os.environ.get("GATEWAY", "http://localhost:8080")
KEYCLOAK = os.environ.get("KEYCLOAK", "http://localhost:8180")
PASSWORD = os.environ["TALENTLENS_DEMO_PASSWORD"]
RUN = uuid.uuid4().hex[:8]

DESCRIPTION = """We build event-driven payment services. You will design APIs, deploy services to production,
monitor them, improve performance and mentor other engineers."""

# name, years, skills, what they did
PEOPLE = [
    ("Asha Rao", 7, "Java, Spring Boot, Kafka, PostgreSQL, Kubernetes, AWS, Docker",
     "Designed event-driven payment services and deployed them to production. Mentored engineers."),
    ("Ben Okafor", 7, "Java, Spring Boot, Kafka, PostgreSQL, Kubernetes, AWS, Docker",
     "Designed event-driven payment services and deployed them to production. Mentored engineers."),
    ("Chloe Martin", 5, "Java, Spring Boot, Kafka, PostgreSQL, Docker",
     "Built APIs for order services, monitored them in production and improved performance."),
    ("Diego Santos", 6, "Java, Spring Boot, PostgreSQL, AWS",
     "Developed payment APIs and improved database performance."),
    ("Emi Tanaka", 3, "Java, Spring Boot, Kafka, Docker",
     "Built services that process events and deployed them."),
    ("Farid Aziz", 9, "Java, PostgreSQL",
     "Maintained a billing system and mentored new engineers."),
    ("Greta Lind", 2, "Java, Spring Boot, Docker",
     "Built internal tools and small APIs."),
    ("Hassan Ali", 4, "Python, Django, PostgreSQL, AWS",
     "Designed APIs for a shop and deployed them to production."),
    ("Ines Costa", 1, "JavaScript, React",
     "Built pages for a travel site."),
]


# --- Talking to the API

def http(method, url, body=None, token=None, headers=None):
    data = body if isinstance(body, (bytes, type(None))) else json.dumps(body).encode()
    request = urllib.request.Request(url, data, method=method)
    if data is not None:
        request.add_header("Content-Type", "application/json")
    if token:
        request.add_header("Authorization", "Bearer " + token)
    for name, value in (headers or {}).items():
        request.add_header(name, value)
    for attempt in range(10):
        try:
            with urllib.request.urlopen(request, timeout=30) as response:
                text = response.read()
                return response.status, json.loads(text) if text else None
        except urllib.error.HTTPError as error:
            text = error.read()
            if error.code == 429:
                time.sleep(int(error.headers.get("Retry-After", "1")))
                continue
            try:
                return error.code, json.loads(text) if text else None
            except ValueError:
                return error.code, text.decode(errors="replace")
    raise SystemExit("Still limited after 10 attempts: " + url)


def call(user, method, path, body=None, expect=(200, 201, 202, 204), headers=None):
    status, answer = http(method, GATEWAY + "/api/v1" + path, body, user and TOKENS[user], headers)
    if status not in (expect if isinstance(expect, tuple) else (expect,)):
        raise SystemExit(f"\nFAILED: {method} {path} as {user} answered {status}, expected {expect}:\n{answer}")
    return answer


def login(username):
    """Keycloak prepares itself during the first login, which can take a while on a busy computer."""
    form = urllib.parse.urlencode({"grant_type": "password", "client_id": "talentlens-api",
                                   "username": username, "password": PASSWORD}).encode()
    for attempt in range(5):
        try:
            status, answer = http("POST", KEYCLOAK + "/realms/talentlens/protocol/openid-connect/token", form,
                                  headers={"Content-Type": "application/x-www-form-urlencoded"})
            break
        except (TimeoutError, urllib.error.URLError) as error:
            print(f"  Waiting for Keycloak ({error})")
    else:
        raise SystemExit("Keycloak does not answer")
    if status != 200:
        raise SystemExit(f"Could not log in as {username}: {status} {answer}")
    return answer["access_token"]


def user_id(username):
    payload = TOKENS[username].split(".")[1]
    return json.loads(base64.urlsafe_b64decode(payload + "=" * (-len(payload) % 4)))["sub"]


def upload(candidate, filename, content):
    boundary = uuid.uuid4().hex
    body = (f'--{boundary}\r\nContent-Disposition: form-data; name="candidateId"\r\n\r\n{candidate}\r\n'
            f'--{boundary}\r\nContent-Disposition: form-data; name="file"; filename="{filename}"\r\n'
            "Content-Type: application/octet-stream\r\n\r\n").encode() + content + f"\r\n--{boundary}--\r\n".encode()
    return call("recruiter", "POST", "/resumes", body,
                headers={"Content-Type": "multipart/form-data; boundary=" + boundary})


def wait(what, check, seconds=60):
    """Services tell each other through events, so results arrive a moment later."""
    deadline = time.time() + seconds
    while time.time() < deadline:
        result = check()
        if result:
            return result
        time.sleep(0.5)
    raise SystemExit(f"\nFAILED: waited {seconds} s for {what}")


def check(what, condition):
    if not condition:
        raise SystemExit("\nFAILED: " + what)
    print("  ok   " + what)


def step(title):
    print(f"\n{title}")


def docx(lines):
    paragraphs = "".join(f"<w:p><w:r><w:t>{line}</w:t></w:r></w:p>" for line in lines)
    files = {
        "[Content_Types].xml": '<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">'
        '<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>'
        '<Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument'
        '.wordprocessingml.document.main+xml"/></Types>',
        "_rels/.rels": '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">'
        '<Relationship Id="r1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/'
        'officeDocument" Target="word/document.xml"/></Relationships>',
        "word/document.xml": '<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">'
        f"<w:body>{paragraphs}</w:body></w:document>",
    }
    buffer = io.BytesIO()
    with zipfile.ZipFile(buffer, "w") as archive:
        for name, content in files.items():
            archive.writestr(name, '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>' + content)
    return buffer.getvalue()


def resume(number, name, years, skills, work):
    school = ["Northern University", "City College", "Lakeside Institute"][number % 3]
    return docx([name, f"{name.split()[0].lower()}@example.com", f"+44 20 7946 0{number:03}", "Experience",
                 f"Backend Engineer, Example {chr(65 + number)} Ltd", f"Jan {2024 - years} - Dec 2023", work,
                 "Skills", skills, "Education", f"B.Sc. Computer Science, {school}, {2023 - years}"])


# --- The walkthrough

print("TalentLens demo. All people are invented.")
TOKENS = {name: login(name) for name in
          ("admin", "recruiter", "hiring.manager", "interviewer1", "interviewer2", "interviewer3")}

step("1. The recruiter posts a job")
job = call("recruiter", "POST", "/jobs", {
    "title": f"Senior Backend Engineer ({RUN})", "department": "Payments", "location": "Remote",
    "employmentType": "FULL_TIME", "description": DESCRIPTION, "minYearsExperience": 5,
    "hiringManagerId": user_id("hiring.manager"),
    "skills": [{"name": n, "requirement": r, "importance": i} for n, r, i in (
        ("Java", "REQUIRED", 5), ("Spring Boot", "REQUIRED", 5), ("Kafka", "REQUIRED", 3),
        ("k8s", "REQUIRED", 2), ("PostgreSQL", "PREFERRED", 3), ("AWS", "PREFERRED", 2))]})["id"]
call("recruiter", "POST", f"/jobs/{job}/publish")
print(f"  Job {job}")

step(f"2. {len(PEOPLE) + 1} people apply, each with a resume")
candidates, applications = {}, {}
for number, (name, years, skills, work) in enumerate(PEOPLE + [("Jonas Weber", 0, "", "")]):
    first, last = name.split()
    candidate = call("recruiter", "POST", "/candidates", {
        "firstName": first, "lastName": last, "email": f"{first.lower()}.{RUN}@example.com",
        "source": "CAREERS_PAGE", "consentGiven": True})["id"]
    content = resume(number, name, years, skills, work) if skills else docx([""])
    candidates[name] = {"id": candidate, "resume": upload(candidate, first + ".docx", content)["id"]}
    applications[name] = call("recruiter", "POST", "/applications", {"jobId": job, "candidateId": candidate})["id"]
names = {application: name for name, application in applications.items()}

step("3. The app reads the resumes and ranks the applicants")
started = time.time()


def ranked():
    ranking = call("hiring.manager", "GET", f"/matching/jobs/{job}/rankings", expect=(200, 404))
    rows = (ranking or {}).get("content", [])
    return rows if len(rows) == len(applications) and all(r["status"] in ("COMPUTED", "FAILED") for r in rows) else None


rows = wait("the ranking", ranked)
for row in rows:
    place = f"{row['rank']}." if row["rank"] else "-"
    score = "" if row["totalScore"] is None else f"{row['totalScore']:5.1f}"
    print(f"  {place:<3} {names[row['applicationId']]:<13} {score:<5} {row['topReasons'][0]}")
by_name = {names[row["applicationId"]]: row for row in rows}
check(f"ranked {time.time() - started:.1f} s after the last application", True)
check("scores are sorted", [r["totalScore"] for r in rows if r["totalScore"] is not None]
      == sorted((r["totalScore"] for r in rows if r["totalScore"] is not None), reverse=True))
check("Asha and Ben, with the same qualifications but other names and schools, share a rank and score",
      (by_name["Asha Rao"]["rank"], by_name["Asha Rao"]["totalScore"])
      == (by_name["Ben Okafor"]["rank"], by_name["Ben Okafor"]["totalScore"]))
check("Jonas's empty resume is reported for a person to look at", by_name["Jonas Weber"]["status"] == "FAILED")
check("Ines lacks most required skills: flagged, not rejected", by_name["Ines Costa"]["belowThreshold"])
check("interviewers cannot see the ranking",
      call("interviewer1", "GET", f"/matching/jobs/{job}/rankings", expect=403) is not None)

step("4. Why does Emi have her score?")
score = call("hiring.manager", "GET", f"/matching/applications/{applications['Emi Tanaka']}/score")
for sentence in score["explanation"]:
    print("  - " + sentence)

step("5. The hiring manager cares more about experience")
before = by_name["Farid Aziz"]["totalScore"]
call("hiring.manager", "PUT", f"/matching/jobs/{job}/scoring-weights",
     {"requiredSkills": 0.3, "preferredSkills": 0.1, "experience": 0.5, "textRelevance": 0.1})
after = wait("new scores", lambda: (lambda s: s["status"] == "COMPUTED" and s["totalScore"] != before and s)(
    call("hiring.manager", "GET", f"/matching/applications/{applications['Farid Aziz']}/score")))
check(f"Farid, with 9 years, went from {before} to {after['totalScore']}", after["totalScore"] > before)

step("6. Chloe is invited to three interviews")
chloe = applications["Chloe Martin"]
for stage in ("SCREENING", "INTERVIEW"):
    call("recruiter", "POST", f"/applications/{chloe}/stage", {"toStage": stage})
wait("the job to reach the evaluation service", lambda: call(
    "hiring.manager", "POST", f"/evaluation/jobs/{job}/scorecard-template", {
        "name": "Backend interview", "competencies": [
            {"name": "Problem solving", "weight": 0.4, "ratingGuide": "4: compares several solutions unprompted"},
            {"name": "Code quality", "weight": 0.35, "ratingGuide": "4: clean, tested, easy to change"},
            {"name": "Communication", "weight": 0.25, "ratingGuide": "4: explains trade-offs clearly"}]},
    expect=(201, 404)).get("id"))
wait("the application to reach the evaluation service", lambda: "submittedCount" in call(
    "hiring.manager", "GET", f"/evaluation/applications/{chloe}/summary", expect=(200, 404)))
interviews = {}
for person, kind in (("interviewer1", "TECHNICAL"), ("interviewer2", "SYSTEM_DESIGN"), ("interviewer3", "BEHAVIORAL")):
    interviews[person] = call("recruiter", "POST", "/evaluation/interviews", {
        "applicationId": chloe, "interviewerId": user_id(person), "interviewType": kind,
        "scheduledAt": "2030-01-15T10:00:00Z"})
resume_path = "/resumes/" + candidates["Chloe Martin"]["resume"]
wait("the interviewer's access to the resume", lambda: call(
    "interviewer1", "GET", resume_path, expect=(200, 404)).get("status") == "PARSED")
check("an interviewer can open Chloe's resume",
      call("interviewer1", "GET", resume_path + "/download")["url"].startswith("http"))
check("but nobody else's",
      call("interviewer1", "GET", "/resumes/" + candidates["Asha Rao"]["resume"], expect=404) is not None)

step("7. The interviewers write their feedback independently")
feedback = {"interviewer1": ((3, 4, 3), "YES"), "interviewer2": ((4, 3, 3), "STRONG_YES"),
            "interviewer3": ((3, 3, 4), "YES")}
for person, (ratings, recommendation) in feedback.items():
    if person == "interviewer2":
        check("interviewer 2 cannot read the first scorecard yet", call(
            person, "GET", f"/evaluation/applications/{chloe}/scorecards", expect=403)["type"].endswith("blind-feedback"))
    path = "/evaluation/scorecards/" + interviews[person]["scorecardId"]
    competencies = call(person, "GET", path)["competencies"]
    call(person, "PUT", path, {"recommendation": recommendation, "summary": "Would work well in the team.", "ratings": [
        {"competencyId": c["id"], "rating": r, "evidence": "Example from the interview."}
        for c, r in zip(competencies, ratings)]})
    call(person, "POST", path + "/submit")
    if person == "interviewer2":
        check("after submitting, they can", len(call(
            person, "GET", f"/evaluation/applications/{chloe}/scorecards")) == 2)

step("8. The hiring manager sees everything in one place and decides")
view = call("hiring.manager", "GET", f"/applications/{chloe}/decision-view")
print(f"  Stage {view['application']['stage']}, match score {view['matchScore']['totalScore']}, "
      f"interviews {view['evaluation']['weightedAverage']} of 4")
print("  " + ", ".join(f"{name}: {value}" for name, value in view["evaluation"]["competencyAverages"].items()))
check("all three scorecards count", view["evaluation"]["submittedCount"] == 3 and not view["unavailable"])
check("the interviewers agree", not view["evaluation"]["highDisagreement"])
check("a recruiter cannot make the offer",
      call("recruiter", "POST", f"/applications/{chloe}/stage", {"toStage": "OFFER"}, expect=403) is not None)
for stage in ("OFFER", "HIRED"):
    call("hiring.manager", "POST", f"/applications/{chloe}/stage", {"toStage": stage})
history = call("hiring.manager", "GET", f"/applications/{chloe}/history")
check("history: " + " > ".join(h["toStage"] for h in history), history[-1]["toStage"] == "HIRED")

step("9. Diego asks for his data to be deleted")
diego = candidates["Diego Santos"]
link = call("admin", "POST", f"/candidates/{diego['id']}/privacy-link")
mine = call(None, "POST", "/privacy/data", {"token": link["token"]})
check(f"without a login he sees what is stored: {mine['firstName']} {mine['lastName']}, "
      f"{len(mine['applications'])} application", mine["resumeStored"])
call(None, "POST", "/privacy/erase", {"token": link["token"]}, expect=204)
call("admin", "GET", f"/candidates/{diego['id']}", expect=404)
for what, path in (("resume", "/resumes/" + diego["resume"]),
                   ("score", f"/matching/applications/{applications['Diego Santos']}/score"),
                   ("feedback", f"/evaluation/applications/{applications['Diego Santos']}/summary")):
    wait(f"the {what} to be erased", lambda: "status" in call("admin", "GET", path, expect=(200, 404))
         and http("GET", GATEWAY + "/api/v1" + path, token=TOKENS["admin"])[0] == 404)
    check(f"his {what} is gone", True)

print("\nEverything worked.")
sys.exit(0)
