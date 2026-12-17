package no.nav.aap.statistikk.saksstatistikk

import java.time.Duration
import java.time.LocalDateTime

internal fun nærNokITid(originalTid: LocalDateTime, nyTid: LocalDateTime): Boolean {
    val duration = Duration.between(originalTid, nyTid)
    return duration.abs().toMillis() <= 10
}
