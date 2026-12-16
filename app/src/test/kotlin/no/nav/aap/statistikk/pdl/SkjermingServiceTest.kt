package no.nav.aap.statistikk.pdl

import no.nav.aap.statistikk.behandling.Behandling
import no.nav.aap.statistikk.behandling.BehandlingStatus
import no.nav.aap.statistikk.behandling.BehandlingTilstand
import no.nav.aap.statistikk.behandling.SøknadsFormat
import no.nav.aap.statistikk.behandling.TypeBehandling
import no.nav.aap.statistikk.behandling.Versjon
import no.nav.aap.statistikk.integrasjoner.pdl.Adressebeskyttelse
import no.nav.aap.statistikk.integrasjoner.pdl.Gradering
import no.nav.aap.statistikk.integrasjoner.pdl.PdlGateway
import no.nav.aap.statistikk.integrasjoner.pdl.PdlIdent
import no.nav.aap.statistikk.integrasjoner.pdl.PdlPerson
import no.nav.aap.statistikk.person.Ident
import no.nav.aap.statistikk.person.Person
import no.nav.aap.statistikk.sak.Sak
import no.nav.aap.statistikk.sak.Saksnummer
import no.nav.aap.statistikk.skjerming.SkjermingService
import no.nav.aap.statistikk.testutils.fakes.FakePdlGateway
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.net.http.HttpConnectTimeoutException
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import java.util.*

class SkjermingServiceTest {

    private val behandling = Behandling(
        referanse = UUID.randomUUID(),
        sak = Sak(
            saksnummer = Saksnummer("234"),
            person = Person(ident = Ident("130289")),
            sistOppdatert = LocalDateTime.now(),
        ),
        typeBehandling = TypeBehandling.Førstegangsbehandling,
        opprettetTid = LocalDateTime.now(),
        tilstand = BehandlingTilstand(
            status = BehandlingStatus.UTREDES,
            mottattTid = LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS),
            versjon = Versjon(
                verdi = "xxx",
            ),
            søknadsformat = SøknadsFormat.PAPIR,
        ),
    )

    @Test
    fun `returnerer skjermet-true om noen av relaterte identer er skjermet`() {
        val service =
            SkjermingService(FakePdlGateway(identerHemmelig = mapOf(Ident("123") to true, Ident("456") to false)))

        assertThat(
            service.erSkjermet(behandling.copy(relaterteIdenter = listOf(Ident("123"))).identerPåBehandling()),
        ).isTrue()
        assertThat(
            service.erSkjermet(behandling.copy(relaterteIdenter = listOf(Ident("456"))).identerPåBehandling()),
        ).isFalse()
        assertThat(
            service.erSkjermet(
                behandling.copy(relaterteIdenter = listOf(Ident("123"), Ident("456"))).identerPåBehandling(),
            ),
        ).isTrue()
    }

    @Test
    fun `returnerer skjermet om personen på saken er skjermet`() {
        val service =
            SkjermingService(
                FakePdlGateway(
                    identerHemmelig = mapOf(
                        Ident("123") to true,
                        behandling.sak.person.ident to true,
                    ),
                ),
            )

        assertThat(service.erSkjermet(behandling.identerPåBehandling())).isTrue()
    }

    @Test
    fun `returnerer false om ingen relaterte er skjermede om personen på saken er skjermet`() {
        val service = SkjermingService(FakePdlGateway(identerHemmelig = mapOf()))

        assertThat(service.erSkjermet(behandling.identerPåBehandling())).isFalse()
    }

    @Test
    fun `returnerer false om ingen gradering er satt`() {
        val service = SkjermingService(FakePdlGateway(identerHemmelig = mapOf(Ident("130289") to null)))

        assertThat(service.erSkjermet(behandling.identerPåBehandling())).isFalse()
    }

    @Test
    fun `fortrolig adresse utløser ikke skjerming`() {
        val service = skjermingMedGradering(Gradering.FORTROLIG)

        assertThat(service.erSkjermet(behandling.identerPåBehandling())).isFalse()
    }

    @Test
    fun `strengt fortrolig adresse utløser skjerming`() {
        val service = skjermingMedGradering(Gradering.STRENGT_FORTROLIG)

        assertThat(service.erSkjermet(behandling.identerPåBehandling())).isTrue()
    }

    @Test
    fun `strengt fortrolig adresse i utlandet utløser skjerming`() {
        val service = skjermingMedGradering(Gradering.STRENGT_FORTROLIG_UTLAND)

        assertThat(service.erSkjermet(behandling.identerPåBehandling())).isTrue()
    }

    @Test
    fun `om pdl-kall feiler med timeout, kastes exception`() {
        val service = SkjermingService(object : PdlGateway {
            override fun hentPersoner(identer: List<Ident>): List<PdlPerson> =
                throw HttpConnectTimeoutException("oopsie")

            override fun hentIdenter(ident: Ident) = listOf(PdlIdent(ident = ident.ident, historisk = false))
        })

        assertThrows<HttpConnectTimeoutException> {
            service.erSkjermet(behandling.identerPåBehandling())
        }
    }

    private fun skjermingMedGradering(gradering: Gradering): SkjermingService =
        SkjermingService(object : PdlGateway by FakePdlGateway() {
            override fun hentPersoner(identer: List<Ident>): List<PdlPerson> =
                identer.map { PdlPerson(listOf(Adressebeskyttelse(gradering))) }
        })
}
