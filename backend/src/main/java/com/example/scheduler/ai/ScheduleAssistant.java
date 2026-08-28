package com.example.scheduler.ai;

import java.time.ZoneId;

/**
 * The seam the whole feature hangs on.
 *
 * <p>One method, no provider vocabulary, no Spring types. Everything downstream
 * -- validation, the failure taxonomy, the controller, the tests -- is written
 * against this interface, so swapping a live model for the offline
 * {@link MockScheduleAssistant} changes exactly one bean definition in
 * {@link AiProviderConfig} and nothing else.
 *
 * <p>Implementations are untrusted by construction. Whatever comes back is run
 * through {@link ScheduleProposalValidator} before any human sees it.
 */
public interface ScheduleAssistant {

    /**
     * Interprets an operator's phrasing as a schedule.
     *
     * @param naturalLanguage already sanitised by {@link ScheduleAssistantService}:
     *                        capped at 500 characters, control characters stripped
     * @param defaultZone     the zone to assume when the text names none
     * @return an unvalidated proposal
     * @throws AiUnavailableException if the provider could not be reached, timed
     *                                out, rate-limited, or returned something
     *                                that is not the agreed shape
     */
    ScheduleProposal propose(String naturalLanguage, ZoneId defaultZone);
}
