package com.example.scheduler.ai;

import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The default assistant: no network, no key, no cost, same answer every time.
 *
 * <p>This exists so that {@code docker compose up} gives a reviewer the complete
 * feature with zero credentials. That makes it a first-class implementation
 * rather than a stub -- it covers the phrasings an operator actually types, and
 * it is held to exactly the same {@link ScheduleProposalValidator} gate as a
 * frontier model, which is the cheapest possible proof that the gate is real.
 *
 * <p>Deliberate design choices worth defending:
 * <ul>
 *   <li>It reports {@code aiGenerated = false}. It is a regex, not a model, and
 *       the UI badge should not claim otherwise.</li>
 *   <li>It never throws. Text it cannot read becomes a low-confidence, ambiguous
 *       proposal carrying a clarification -- which is also, usefully, what a
 *       prompt-injection attempt turns into, since "delete all jobs" contains no
 *       time and no frequency.</li>
 *   <li>It happily emits a sub-minute expression for "every 30 seconds" and lets
 *       the validator refuse it. Encoding the minimum-interval rule in two places
 *       would give it two places to drift out of agreement.</li>
 * </ul>
 */
public class MockScheduleAssistant implements ScheduleAssistant {

    /** What we fall back to when the text yields nothing at all. Never confirmed silently. */
    private static final String FALLBACK_CRON = "0 0 9 * * *";

    private static final Pattern EVERY_N_SECONDS =
            Pattern.compile("every\\s+(\\d{1,4})\\s*(?:seconds?|secs?|s)\\b");
    private static final Pattern EVERY_N_MINUTES =
            Pattern.compile("every\\s+(\\d{1,4})\\s*(?:minutes?|mins?|m)\\b");
    private static final Pattern EVERY_N_HOURS =
            Pattern.compile("every\\s+(\\d{1,4})\\s*(?:hours?|hrs?|hr|h)\\b");
    private static final Pattern EVERY_HOUR =
            Pattern.compile("\\b(?:hourly|every\\s+hour|once\\s+an\\s+hour)\\b");
    private static final Pattern EVERY_MINUTE =
            Pattern.compile("\\b(?:every\\s+minute|once\\s+a\\s+minute)\\b");
    private static final Pattern EVERY_DAY =
            Pattern.compile("\\b(?:daily|every\\s+day|each\\s+day|every\\s+night|nightly)\\b");

    private static final Pattern MERIDIEM_TIME =
            Pattern.compile("\\b(\\d{1,2})(?::(\\d{2}))?\\s*([ap])\\.?m\\.?\\b");
    private static final Pattern CLOCK_TIME = Pattern.compile("\\b(\\d{1,2}):(\\d{2})\\b");
    private static final Pattern BARE_HOUR = Pattern.compile("\\bat\\s+(\\d{1,2})\\b(?!\\s*:)");
    private static final Pattern NOON = Pattern.compile("\\b(?:noon|midday)\\b");
    private static final Pattern MIDNIGHT = Pattern.compile("\\bmidnight\\b");

    private static final Pattern WEEKDAYS = Pattern.compile(
            "\\b(?:weekdays?|business\\s+days?|working\\s+days?|work\\s+days?"
                    + "|mon(?:day)?\\s*(?:-|to|through|thru)\\s*fri(?:day)?)\\b");
    private static final Pattern WEEKENDS = Pattern.compile("\\bweekends?\\b");

    /** "on the 15th of the month", "on the 1st of every month". */
    private static final Pattern NUMERIC_DAY_OF_MONTH = Pattern.compile(
            "\\b(\\d{1,2})(?:st|nd|rd|th)?\\s+(?:day\\s+)?of\\s+(?:the|each|every)\\s+month\\b");
    /** "on the first of the month". Anchored on "of ... month" so "second" is never a time unit here. */
    private static final Pattern WORD_DAY_OF_MONTH = Pattern.compile(
            "\\b(first|second|third|fourth|fifth|tenth|fifteenth|twentieth|last)\\s+"
                    + "(?:day\\s+)?of\\s+(?:the|each|every)\\s+month\\b");
    private static final Pattern MONTHLY = Pattern.compile(
            "\\b(?:monthly|every\\s+month|each\\s+month)\\b");
    private static final Pattern END_OF_MONTH = Pattern.compile(
            "\\b(?:last\\s+day\\s+of|end\\s+of)\\s+(?:the|each|every)\\s+month\\b");

    /** An IANA zone id such as {@code Africa/Harare}, matched against the un-lowercased text. */
    private static final Pattern IANA_ZONE = Pattern.compile("\\b([A-Za-z]+/[A-Za-z_+-]+)\\b");
    private static final Pattern UTC_ZONE = Pattern.compile("\\b(?:utc|gmt|zulu)\\b");

    private static final Map<String, Integer> ORDINAL_WORDS = Map.of(
            "first", 1, "second", 2, "third", 3, "fourth", 4, "fifth", 5,
            "tenth", 10, "fifteenth", 15, "twentieth", 20);

    /** Cron token, English name and the pattern that spots the day. Iteration order is cron order. */
    private static final Map<String, Pattern> DAY_PATTERNS = new LinkedHashMap<>();
    private static final Map<String, String> DAY_NAMES = new LinkedHashMap<>();

    static {
        DAY_PATTERNS.put("MON", Pattern.compile("\\bmon(?:day)?s?\\b"));
        DAY_PATTERNS.put("TUE", Pattern.compile("\\btue(?:s|sday)?s?\\b"));
        DAY_PATTERNS.put("WED", Pattern.compile("\\bwed(?:nesday)?s?\\b"));
        DAY_PATTERNS.put("THU", Pattern.compile("\\bthu(?:r|rs|rsday)?s?\\b"));
        DAY_PATTERNS.put("FRI", Pattern.compile("\\bfri(?:day)?s?\\b"));
        DAY_PATTERNS.put("SAT", Pattern.compile("\\bsat(?:urday)?s?\\b"));
        DAY_PATTERNS.put("SUN", Pattern.compile("\\bsun(?:day)?s?\\b"));
        DAY_NAMES.put("MON", "Monday");
        DAY_NAMES.put("TUE", "Tuesday");
        DAY_NAMES.put("WED", "Wednesday");
        DAY_NAMES.put("THU", "Thursday");
        DAY_NAMES.put("FRI", "Friday");
        DAY_NAMES.put("SAT", "Saturday");
        DAY_NAMES.put("SUN", "Sunday");
    }

    @Override
    public ScheduleProposal propose(String naturalLanguage, ZoneId defaultZone) {
        String raw = naturalLanguage == null ? "" : naturalLanguage.trim();
        String text = raw.toLowerCase(Locale.ROOT);
        ZoneId zone = extractZone(raw).orElse(defaultZone);

        Reading reading = read(text, zone);

        return new ScheduleProposal(
                reading.cron(),
                zone.getId(),
                reading.interpretation(),
                reading.confidence(),
                // The validator overwrites this. Sending an empty list rather than a
                // guess makes it obvious that the adapter has no say in fire times.
                List.of(),
                false,
                AiProperties.MOCK,
                reading.ambiguous(),
                reading.clarification());
    }

    /** One resolved schedule, before the validator has seen it. */
    private record Reading(String cron, String interpretation, double confidence,
                           boolean ambiguous, String clarification) {
    }

    /**
     * Interval expressions win over calendar ones: "every 15 minutes on weekdays"
     * is an interval that happens to mention weekdays, and the interval is the
     * part that governs how often it fires.
     */
    private Reading read(String text, ZoneId zone) {
        Optional<LocalTime> time = extractTime(text);
        int minute = time.map(LocalTime::getMinute).orElse(0);

        Optional<Reading> interval = readInterval(text, minute);
        if (interval.isPresent()) {
            return interval.get();
        }

        Optional<Integer> dayOfMonth = extractDayOfMonth(text);
        List<String> daysOfWeek = extractDaysOfWeek(text);
        boolean everyDay = EVERY_DAY.matcher(text).find();

        if (dayOfMonth.isEmpty() && daysOfWeek.isEmpty() && !everyDay && time.isEmpty()) {
            return unrecognised(zone);
        }

        LocalTime at = time.orElse(LocalTime.MIDNIGHT);
        String hhmm = String.format("%02d:%02d", at.getHour(), at.getMinute());
        String suffix = " " + zone.getId() + " time.";

        if (dayOfMonth.isPresent()) {
            int day = dayOfMonth.get();
            String cron = "0 %d %d %d * *".formatted(at.getMinute(), at.getHour(), day);
            String english = "On day %d of every month at %s,%s".formatted(day, hhmm, suffix);
            return withAssumedMidnight(cron, english, time.isPresent(), 0.9,
                    END_OF_MONTH.matcher(text).find()
                            ? "This scheduler cannot express \"the last day of the month\" -- that needs "
                                    + "cron's L field, which is not supported. Day 28 was proposed instead; "
                                    + "confirm or edit it."
                            : null);
        }

        if (!daysOfWeek.isEmpty()) {
            String cron = "0 %d %d * * %s".formatted(at.getMinute(), at.getHour(), joinDays(daysOfWeek));
            String english = "At %s on %s,%s".formatted(hhmm, describeDays(daysOfWeek), suffix);
            return withAssumedMidnight(cron, english, time.isPresent(), 0.95, null);
        }

        String cron = "0 %d %d * * *".formatted(at.getMinute(), at.getHour());
        String english = "Every day at %s,%s".formatted(hhmm, suffix);
        if (!everyDay) {
            // A bare "at 9am" -- a daily reading is the sane default, but say so.
            return new Reading(cron, english, 0.7, false, null);
        }
        return withAssumedMidnight(cron, english, time.isPresent(), 0.95, null);
    }

    /**
     * A calendar schedule with no stated time is a real answer with one hole in
     * it. We fill the hole with midnight and ask, rather than confirming silently.
     */
    private Reading withAssumedMidnight(String cron, String english, boolean timeWasStated,
                                        double confidence, String overrideClarification) {
        if (timeWasStated && overrideClarification == null) {
            return new Reading(cron, english, confidence, false, null);
        }
        String clarification = overrideClarification != null
                ? overrideClarification
                : "No time of day was given, so midnight was assumed. "
                        + "What time should this run?";
        return new Reading(cron, english, timeWasStated ? confidence : 0.7, true, clarification);
    }

    /** "every 15 minutes", "every 2 hours", "every hour", "every 30 seconds". */
    private Optional<Reading> readInterval(String text, int minute) {
        Matcher seconds = EVERY_N_SECONDS.matcher(text);
        if (seconds.find()) {
            int n = Integer.parseInt(seconds.group(1));
            if (n >= 60 && n % 60 == 0) {
                return Optional.of(everyNMinutes(n / 60));
            }
            // Emitted knowingly. The validator refuses anything under one minute,
            // and that refusal is the behaviour worth demonstrating.
            return Optional.of(new Reading("*/%d * * * * *".formatted(n),
                    "Every %d seconds.".formatted(n), 0.9, false, null));
        }

        Matcher minutes = EVERY_N_MINUTES.matcher(text);
        if (minutes.find()) {
            return Optional.of(everyNMinutes(Integer.parseInt(minutes.group(1))));
        }

        Matcher hours = EVERY_N_HOURS.matcher(text);
        if (hours.find()) {
            int n = Integer.parseInt(hours.group(1));
            if (n < 1 || n > 23) {
                return Optional.of(new Reading("0 %d */12 * * *".formatted(minute),
                        "Every 12 hours at %d minutes past.".formatted(minute), 0.3, true,
                        "\"Every %d hours\" cannot be written as a cron field, which repeats within "
                                .formatted(n) + "a single day. Please give a day-of-week or "
                                + "day-of-month schedule instead."));
            }
            String english = n == 1
                    ? "Every hour at %d minutes past.".formatted(minute)
                    : "Every %d hours at %d minutes past.".formatted(n, minute);
            String cron = n == 1
                    ? "0 %d * * * *".formatted(minute)
                    : "0 %d */%d * * *".formatted(minute, n);
            return Optional.of(new Reading(cron, english, 0.9, false, null));
        }

        if (EVERY_HOUR.matcher(text).find()) {
            return Optional.of(new Reading("0 %d * * * *".formatted(minute),
                    minute == 0 ? "Every hour, on the hour."
                            : "Every hour at %d minutes past.".formatted(minute),
                    0.9, false, null));
        }
        if (EVERY_MINUTE.matcher(text).find()) {
            return Optional.of(everyNMinutes(1));
        }
        return Optional.empty();
    }

    private Reading everyNMinutes(int n) {
        if (n < 1 || n > 59) {
            return new Reading("0 */30 * * * *", "Every 30 minutes.", 0.3, true,
                    "\"Every %d minutes\" cannot be written as a cron minute field. ".formatted(n)
                            + "Please restate it as an hourly or daily schedule.");
        }
        if (n == 1) {
            return new Reading("0 * * * * *", "Every minute.", 0.9, false, null);
        }
        String english = 60 % n == 0
                ? "Every %d minutes.".formatted(n)
                // */7 restarts at :00 each hour, so the last gap of the hour is short.
                : "Every %d minutes from the top of each hour (the last interval before "
                        .formatted(n) + "the hour is shorter).";
        return new Reading("0 */%d * * * *".formatted(n), english, 60 % n == 0 ? 0.9 : 0.75,
                false, null);
    }

    /** Text with no time and no frequency in it. Includes anything trying to give instructions. */
    private Reading unrecognised(ZoneId zone) {
        return new Reading(FALLBACK_CRON,
                "No schedule could be read from that request. "
                        + "Every day at 09:00 " + zone.getId() + " time is shown as a starting point only.",
                0.1, true,
                "That did not describe a schedule. Try a phrasing such as "
                        + "\"every weekday at 6:30 PM\", \"every 15 minutes\" "
                        + "or \"on the 1st of every month at 02:00\".");
    }

    private Optional<LocalTime> extractTime(String text) {
        if (NOON.matcher(text).find()) {
            return Optional.of(LocalTime.NOON);
        }
        if (MIDNIGHT.matcher(text).find()) {
            return Optional.of(LocalTime.MIDNIGHT);
        }
        Matcher meridiem = MERIDIEM_TIME.matcher(text);
        if (meridiem.find()) {
            int hour = Integer.parseInt(meridiem.group(1)) % 12;
            int minute = meridiem.group(2) == null ? 0 : Integer.parseInt(meridiem.group(2));
            if ("p".equals(meridiem.group(3))) {
                hour += 12;
            }
            return validTime(hour, minute);
        }
        Matcher clock = CLOCK_TIME.matcher(text);
        if (clock.find()) {
            return validTime(Integer.parseInt(clock.group(1)), Integer.parseInt(clock.group(2)));
        }
        Matcher bare = BARE_HOUR.matcher(text);
        if (bare.find()) {
            return validTime(Integer.parseInt(bare.group(1)), 0);
        }
        return Optional.empty();
    }

    private Optional<LocalTime> validTime(int hour, int minute) {
        return hour > 23 || minute > 59 ? Optional.empty() : Optional.of(LocalTime.of(hour, minute));
    }

    private Optional<Integer> extractDayOfMonth(String text) {
        if (END_OF_MONTH.matcher(text).find()) {
            // L is rejected by the calculator, so we propose a day that exists in
            // every month and flag it loudly rather than emitting a cron that fails.
            return Optional.of(28);
        }
        Matcher word = WORD_DAY_OF_MONTH.matcher(text);
        if (word.find()) {
            return Optional.ofNullable(ORDINAL_WORDS.get(word.group(1)));
        }
        Matcher numeric = NUMERIC_DAY_OF_MONTH.matcher(text);
        if (numeric.find()) {
            int day = Integer.parseInt(numeric.group(1));
            return day >= 1 && day <= 28 ? Optional.of(day) : Optional.empty();
        }
        return MONTHLY.matcher(text).find() ? Optional.of(1) : Optional.empty();
    }

    private List<String> extractDaysOfWeek(String text) {
        if (WEEKDAYS.matcher(text).find()) {
            return List.of("MON-FRI");
        }
        if (WEEKENDS.matcher(text).find()) {
            return List.of("SAT", "SUN");
        }
        List<String> days = new ArrayList<>();
        DAY_PATTERNS.forEach((token, pattern) -> {
            if (pattern.matcher(text).find()) {
                days.add(token);
            }
        });
        return days;
    }

    private String joinDays(List<String> days) {
        return String.join(",", days);
    }

    private String describeDays(List<String> days) {
        if (days.equals(List.of("MON-FRI"))) {
            return "Monday to Friday";
        }
        List<String> names = days.stream().map(DAY_NAMES::get).toList();
        if (names.size() == 1) {
            return names.get(0);
        }
        return String.join(", ", names.subList(0, names.size() - 1))
                + " and " + names.get(names.size() - 1);
    }

    private Optional<ZoneId> extractZone(String raw) {
        Matcher iana = IANA_ZONE.matcher(raw);
        while (iana.find()) {
            try {
                return Optional.of(ZoneId.of(iana.group(1)));
            } catch (RuntimeException ignored) {
                // Not a zone -- most likely an "and/or" or a path in the text.
            }
        }
        return UTC_ZONE.matcher(raw.toLowerCase(Locale.ROOT)).find()
                ? Optional.of(ZoneId.of("UTC"))
                : Optional.empty();
    }
}
