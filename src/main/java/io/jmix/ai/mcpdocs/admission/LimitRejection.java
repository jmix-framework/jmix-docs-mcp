package io.jmix.ai.mcpdocs.admission;

import java.time.Duration;

/**
 * A limit refused a charge.
 *
 * @param perClient  true if the client's own limit refused, false if the limit shared by all clients did
 * @param retryAfter how long until the refusing limit has room for the same amount again
 */
public record LimitRejection(boolean perClient, Duration retryAfter) {
}
