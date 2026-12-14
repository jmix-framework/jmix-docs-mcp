package io.jmix.ai.mcpdocs.admission;

/** Tokens left in each window of a token budget. */
public record TokenQuota(long perMinute, long perHour, long perDay) {

    @Override
    public String toString() {
        return perMinute + "/min, " + perHour + "/hour, " + perDay + "/day";
    }
}
