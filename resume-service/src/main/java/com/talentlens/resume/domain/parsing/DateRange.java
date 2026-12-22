package com.talentlens.resume.domain.parsing;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * An employment period, such as "Mar 2021 – Present", "03/2019 - 02/2021" or "2015 to 2018".
 *
 * @param end      first month after the period; the current month plus one for ongoing jobs
 * @param position where the text of the range starts and ends within its line
 */
record DateRange(YearMonth start, YearMonth end, boolean ongoing, int position, int positionEnd) {

    private static final List<String> MONTHS =
            List.of("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec");
    private static final String MONTH_NAME = "(?:jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?"
            + "|aug(?:ust)?|sept?(?:ember)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)";
    private static final String POINT = "(?:(" + MONTH_NAME + ")\\.?,?\\s*'?|(0?[1-9]|1[0-2])\\s*[/.]\\s*)?((?:19|20)\\d{2})";
    private static final Pattern RANGE = Pattern.compile(
            "(?<![\\p{L}\\p{N}/])" + POINT + "\\s*(?:-|–|—|\\bto\\b|\\buntil\\b)\\s*(?:" + POINT
                    + "|(present|current|now|today|till date|to date|date|ongoing))(?![\\p{L}\\p{N}])",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    static Optional<DateRange> find(String line, YearMonth now) {
        Matcher m = RANGE.matcher(line);
        while (m.find()) {
            YearMonth start = YearMonth.of(Integer.parseInt(m.group(3)), month(m.group(1), m.group(2), 1));
            boolean ongoing = m.group(7) != null;
            YearMonth end;
            if (ongoing) {
                end = now.plusMonths(1);
            } else {
                int endYear = Integer.parseInt(m.group(6));
                boolean yearOnly = m.group(4) == null && m.group(5) == null;
                // "2015 - 2018" is read as three years; the same year twice as half a year.
                end = yearOnly
                        ? (endYear == start.getYear() ? start.plusMonths(6) : YearMonth.of(endYear, 1))
                        : YearMonth.of(endYear, month(m.group(4), m.group(5), 1)).plusMonths(1);
            }
            if (start.isBefore(end) && !start.isAfter(now)) {
                YearMonth cap = now.plusMonths(1);
                return Optional.of(new DateRange(start, end.isAfter(cap) ? cap : end, ongoing, m.start(), m.end()));
            }
        }
        return Optional.empty();
    }

    /** Removes every date range from the text. */
    static String removeAll(String text) {
        return RANGE.matcher(text).replaceAll(" ");
    }

    LocalDate startDate() {
        return start.atDay(1);
    }

    LocalDate endDate() {
        return ongoing ? null : end.minusMonths(1).atEndOfMonth();
    }

    private static int month(String name, String number, int fallback) {
        if (name != null) {
            return MONTHS.indexOf(name.substring(0, 3).toLowerCase(Locale.ROOT)) + 1;
        }
        return number != null ? Integer.parseInt(number) : fallback;
    }
}
