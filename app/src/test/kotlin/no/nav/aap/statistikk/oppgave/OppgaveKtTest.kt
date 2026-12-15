package no.nav.aap.statistikk.oppgave

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.LocalDateTime
import java.util.*

class OppgaveKtTest {
    @Test
    fun `bygge oppgave fra hendelser`() {
        val behandlingRef = UUID.randomUUID()
        val hendelser = listOf(
            OppgaveHendelse(
                hendelse = HendelseType.OPPRETTET,
                oppgaveId = 123L,
                mottattTidspunkt = LocalDateTime.now(),
                personIdent = "12345678901",
                saksnummer = "S12345",
                behandlingRef = behandlingRef,
                journalpostId = 123,
                enhet = "NAVKontor123",
                avklaringsbehovKode = "Kode123",
                status = Oppgavestatus.OPPRETTET,
                reservertAv = "Saksbehandler123",
                reservertTidspunkt = LocalDateTime.now(),
                opprettetTidspunkt = LocalDateTime.now(),
                endretAv = "SaksbehandlerEndret123",
                endretTidspunkt = LocalDateTime.now(),
                sendtTid = LocalDateTime.now().minusSeconds(1),
                versjon = 12L,
            ),
        )

        val oppgave = hendelser.tilOppgave()

        assertThat(oppgave.enhet.kode).isEqualTo("NAVKontor123")
        assertThat(oppgave.behandlingReferanse!!.referanse).isEqualTo(behandlingRef)
    }

    @Test
    fun `påTidspunkt gir oppgaven slik den var på tidspunktet`() {
        val start = LocalDateTime.of(2024, 1, 1, 10, 0)
        val oppgave = listOf(
            oppgaveHendelse(HendelseType.OPPRETTET, sendtTid = start, enhet = "4491", versjon = 1),
            oppgaveHendelse(
                HendelseType.RESERVERT,
                sendtTid = start.plusMinutes(1),
                enhet = "4491",
                reservertAv = "Z111111",
                versjon = 2,
            ),
            oppgaveHendelse(HendelseType.OPPDATERT, sendtTid = start.plusMinutes(2), enhet = "2103", versjon = 3),
        ).tilOppgave()

        assertThat(oppgave.påTidspunkt(start.minusSeconds(1))).isNull()
        assertThat(oppgave.påTidspunkt(start)!!.enhet.kode).isEqualTo("4491")
        assertThat(oppgave.påTidspunkt(start)!!.reservertAv()).isNull()
        assertThat(oppgave.påTidspunkt(start.plusMinutes(1))!!.reservertAv()?.ident).isEqualTo("Z111111")
        assertThat(oppgave.påTidspunkt(start.plusMinutes(2))!!.enhet.kode).isEqualTo("2103")
        assertThat(oppgave.påTidspunkt(start.plusMinutes(2))!!.reservertAv()).isNull()
    }

    private fun oppgaveHendelse(
        type: HendelseType,
        sendtTid: LocalDateTime,
        enhet: String,
        versjon: Long,
        reservertAv: String? = null,
    ) = OppgaveHendelse(
        hendelse = type,
        oppgaveId = 1L,
        mottattTidspunkt = sendtTid.plusSeconds(1),
        sendtTid = sendtTid,
        enhet = enhet,
        avklaringsbehovKode = "5003",
        status = Oppgavestatus.OPPRETTET,
        reservertAv = reservertAv,
        reservertTidspunkt = reservertAv?.let { sendtTid },
        opprettetTidspunkt = sendtTid,
        endretTidspunkt = sendtTid,
        versjon = versjon,
    )
}
