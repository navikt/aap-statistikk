package no.nav.aap.statistikk.saksstatistikk

import java.time.Duration
import java.time.LocalDateTime
import java.util.LinkedList

/**
 * Bygger historikk for resending fra [originaleHendelser], som er tidligere lagrede
 * statistikkrader, og [oppdaterteHendelser], som er beregnet på nytt for samme behandling.
 *
 * Funksjonen går gjennom de lagrede radene i tidsrekkefølge og beholder tidspunktene.
 * For hver lagret rad velger den data slik:
 * - Hvis det ikke er flere oppdaterte rader å koble til, brukes den siste oppdaterte raden.
 * - Hvis den lagrede raden ligger før neste oppdaterte rad og avstanden er større enn
 *   tidstoleransen i [nærNokITid], gjenbrukes den sist valgte oppdaterte raden hvis den finnes.
 * - Ellers kobles den lagrede raden til neste oppdaterte rad, som gir data til den lagrede raden.
 *
 * Hvis ingen oppdatert rad er valgt ennå og den første er en senere skjermet
 * Vikafossen-rad utenfor tidstoleransen, får den lagrede raden data derfra med
 * enheten satt til `SKJERMET`. Vikafossen-raden er fortsatt tilgjengelig for å koble til en senere rad.
 *
 * Oppdaterte rader som ikke ble koblet til en lagret rad, legges til med sine egne tidspunkter.
 * Funksjonen sorterer resultatet og fjerner påfølgende duplikater, selv om tidspunktene er ulike.
 */
internal fun flettSaksstatistikkHistorikk(
    originaleHendelser: List<BQBehandling>,
    oppdaterteHendelser: List<BQBehandling>,
): List<BQBehandling> {
    val sorterteOppdaterteHendelser = oppdaterteHendelser.sortedBy { it.endretTid }
    val køMedOppdaterteHendelser = LinkedList(sorterteOppdaterteHendelser)

    var sistBrukteOppdaterte: BQBehandling? = null
    val originaleMedOppdaterteData = originaleHendelser
        .sorted()
        .map { original ->
            val førsteOppdaterteIKøen = køMedOppdaterteHendelser.peek()
            val originalErFørKøhodet = førsteOppdaterteIKøen != null &&
                original.endretTid.isBefore(førsteOppdaterteIKøen.endretTid) &&
                !nærNokITid(original.endretTid, førsteOppdaterteIKøen.endretTid)

            val vikafossenRadSomMåMaskeres = førsteOppdaterteIKøen?.takeIf {
                sistBrukteOppdaterte == null && originalErFørKøhodet &&
                    it.ansvarligEnhetKode == NAV_VIKAFOSSEN && it.saksbehandler == SKJERMET
            }

            if (vikafossenRadSomMåMaskeres != null) {
                vikafossenRadSomMåMaskeres.copy(
                    endretTid = original.endretTid,
                    ansvarligEnhetKode = SKJERMET,
                )
            } else {
                val oppdatertGrunnlag = when {
                    førsteOppdaterteIKøen == null -> sorterteOppdaterteHendelser.last()
                    originalErFørKøhodet && sistBrukteOppdaterte != null -> sistBrukteOppdaterte
                    else -> køMedOppdaterteHendelser.poll()
                }
                sistBrukteOppdaterte = oppdatertGrunnlag
                oppdatertGrunnlag.copy(endretTid = original.endretTid)
            }
        }

    // Gamle tidspunkter bevares før påfølgende duplikater fjernes.
    check(
        originaleMedOppdaterteData.map { it.endretTid }
            .toSet() == originaleHendelser.map { it.endretTid }.toSet(),
    )

    return (køMedOppdaterteHendelser.toList() + originaleMedOppdaterteData).sorted()
        .fold(listOf()) { beholdte, hendelse ->
            val sisteBeholdte = beholdte.lastOrNull()
            if (sisteBeholdte == null) {
                beholdte + hendelse
            } else {
                if (sisteBeholdte.ansesSomDuplikat(hendelse)) {
                    beholdte
                } else {
                    beholdte + hendelse
                }
            }
        }
}

internal fun nærNokITid(førsteTid: LocalDateTime, andreTid: LocalDateTime): Boolean {
    val avstand = Duration.between(førsteTid, andreTid)
    return avstand.abs().toMillis() <= 10
}
