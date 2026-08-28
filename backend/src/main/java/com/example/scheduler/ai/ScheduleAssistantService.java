package com.example.scheduler.ai;

import com.example.scheduler.common.ApiExceptions.BadRequestException;
import com.example.scheduler.config.AppProperties;
import java.time.ZoneId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;

/**
 * Sanitise, ask, verify. Nothing else, and nothing persisted.
 *
 * <p>Look at the constructor: there is no repository and no {@code EntityManager}
 * on it, and no {@code @Transactional} anywhere in the class. That is the
 * enforcement mechanism for "the AI writes nothing" -- not a policy in a
 * document, but the absence of a collaborator that could write. Turning a
 * proposal into a job is a separate, ordinary {@code POST /api/v1/jobs} made by
 * a human, which re-runs every validator this proposal already passed.
 *
 * <p>The role check is repeated here even though the controller carries one, for
 * the reason given in {@code SecurityConfig}: an internal caller that bypasses
 * the controller must not bypass the check.
 */
@Service
public class ScheduleAssistantService {

    private static final Logger log = LoggerFactory.getLogger(ScheduleAssistantService.class);

    /**
     * Matches the {@code @Size} on the request and the cap named in the prompt
     * design. Long inputs cost tokens and are the natural carrier for an
     * injection payload; there is no legitimate schedule description this long.
     */
    static final int MAX_INPUT_CHARS = 500;

    private final ScheduleAssistant assistant;
    private final ScheduleProposalValidator validator;
    private final AppProperties appProperties;

    public ScheduleAssistantService(ScheduleAssistant assistant,
                                    ScheduleProposalValidator validator,
                                    AppProperties appProperties) {
        this.assistant = assistant;
        this.validator = validator;
        this.appProperties = appProperties;
    }

    /**
     * Proposes a schedule for a phrase. Reads nothing, writes nothing.
     *
     * @param naturalLanguage the operator's phrasing
     * @param timezone        an optional IANA zone; the application default applies when absent
     * @return a proposal whose cron, zone and fire times have all been verified locally
     * @throws BadRequestException    if the request or the zone is unusable -- the
     *                                operator's fault, and a 400
     * @throws AiUnavailableException if the assistant failed or its answer did not
     *                                survive validation -- not the operator's fault, and a 503
     */
    @PreAuthorize("hasRole('ADMIN')")
    public ScheduleProposal propose(String naturalLanguage, String timezone) {
        String sanitised = sanitise(naturalLanguage);
        // Resolved with the validator's own rule, so an offset the operator typed
        // fails as a 400 here rather than as a confusing 503 after the call.
        ZoneId zone = validator.requireIanaZone(
                timezone == null || timezone.isBlank() ? appProperties.defaultTimezone() : timezone);

        ScheduleProposal raw = assistant.propose(sanitised, zone);
        ScheduleProposal validated = validator.validate(raw, zone);

        log.info("Schedule proposal from {}: cron='{}' zone={} confidence={} ambiguous={}",
                validated.providerUsed(), validated.cronExpression(), validated.timezone(),
                validated.confidence(), validated.ambiguous());
        return validated;
    }

    /**
     * Reduces the input to plain, bounded text before it becomes part of a prompt.
     *
     * <p>Control characters go first: they are invisible in a review screen and
     * are the cheapest way to smuggle structure past a reader. Whitespace is then
     * collapsed so a wall of newlines cannot push the real request out of view,
     * and the result is truncated rather than rejected -- Bean Validation has
     * already refused anything over the limit at the boundary, so reaching this
     * line means an internal caller, and truncating is the safer of the two.
     */
    static String sanitise(String naturalLanguage) {
        if (naturalLanguage == null || naturalLanguage.isBlank()) {
            throw new BadRequestException("request must not be blank");
        }
        String cleaned = naturalLanguage
                .replaceAll("\\p{Cntrl}", " ")
                .replaceAll("\\s+", " ")
                .trim();
        if (cleaned.isEmpty()) {
            throw new BadRequestException("request must contain readable text");
        }
        return cleaned.length() > MAX_INPUT_CHARS
                ? cleaned.substring(0, MAX_INPUT_CHARS)
                : cleaned;
    }
}
