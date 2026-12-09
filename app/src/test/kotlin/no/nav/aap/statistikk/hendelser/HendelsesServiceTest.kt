package no.nav.aap.statistikk.hendelser

import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import no.nav.aap.behandlingsflyt.kontrakt.avklaringsbehov.Definisjon
import no.nav.aap.behandlingsflyt.kontrakt.behandling.Status
import no.nav.aap.behandlingsflyt.kontrakt.behandling.TypeBehandling.Førstegangsbehandling
import no.nav.aap.behandlingsflyt.kontrakt.behandling.TypeBehandling.Revurdering
import no.nav.aap.behandlingsflyt.kontrakt.behandling.ÅrsakTilOpprettelse
import no.nav.aap.behandlingsflyt.kontrakt.hendelse.AvklaringsbehovHendelseDto
import no.nav.aap.behandlingsflyt.kontrakt.hendelse.EndringDTO
import no.nav.aap.behandlingsflyt.kontrakt.statistikk.StoppetBehandling
import no.nav.aap.behandlingsflyt.kontrakt.statistikk.Vurderingsbehov
import no.nav.aap.statistikk.PrometheusProvider
import no.nav.aap.statistikk.avsluttetbehandling.AvsluttetBehandlingService
import no.nav.aap.statistikk.behandling.*
import no.nav.aap.statistikk.hendelseLagret
import no.nav.aap.statistikk.jobber.appender.StatistikkHendelse
import no.nav.aap.statistikk.meldekort.IMeldekortRepository
import no.nav.aap.statistikk.nyBehandlingOpprettet
import no.nav.aap.statistikk.person.Person
import no.nav.aap.statistikk.person.PersonService
import no.nav.aap.statistikk.sak.Sak
import no.nav.aap.statistikk.sak.SakService
import no.nav.aap.statistikk.sak.Saksnummer
import no.nav.aap.statistikk.skjerming.SkjermingService
import no.nav.aap.statistikk.testutils.*
import no.nav.aap.statistikk.testutils.fakes.FakeArbeidsopptrappingRepository
import no.nav.aap.statistikk.testutils.fakes.FakeBehandlingRepository
import no.nav.aap.statistikk.testutils.fakes.FakeBeregningsgrunnlagRepository
import no.nav.aap.statistikk.testutils.fakes.FakeDiagnosePerioderRepository
import no.nav.aap.statistikk.testutils.fakes.FakeDiagnoseRepository
import no.nav.aap.statistikk.testutils.fakes.FakeFritaksvurderingRepository
import no.nav.aap.statistikk.testutils.fakes.FakeInstitusjonsoppholdRepository
import no.nav.aap.statistikk.testutils.fakes.FakeMeldekortRepository
import no.nav.aap.statistikk.testutils.fakes.FakePdlGateway
import no.nav.aap.statistikk.testutils.fakes.FakePersonRepository
import no.nav.aap.statistikk.testutils.fakes.FakeRettighetsTypeRepository
import no.nav.aap.statistikk.testutils.fakes.FakeSakRepository
import no.nav.aap.statistikk.testutils.fakes.FakeSamordningRepository
import no.nav.aap.statistikk.testutils.fakes.FakeTilkjentYtelseRepository
import no.nav.aap.statistikk.testutils.fakes.FakeVedtattStansOpphørRepository
import no.nav.aap.statistikk.testutils.fakes.FakeVilkårsResultatRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.*
import no.nav.aap.statistikk.behandling.ÅrsakTilOpprettelse as DomeneÅrsakTilOpprettelse

class HendelsesServiceTest {
    @Test
    fun `sette inn med relatert behanding`() {
        val currentInstant = Instant.now()
        val clock = Clock.fixed(currentInstant, ZoneId.of("Europe/Oslo"))
        val behandlingRepository = FakeBehandlingRepository()
        val simpleMeterRegistry = SimpleMeterRegistry()
        PrometheusProvider.prometheus = simpleMeterRegistry
        val hendelseLagretCounter = simpleMeterRegistry.hendelseLagret()
        val sakRepository = FakeSakRepository()
        val meldekortRepository = FakeMeldekortRepository()
        val skjermingService = SkjermingService(FakePdlGateway(emptyMap()))

        val hendelsePublisher = FakeHendelsePublisher()

        val rettighetstypeperiodeRepository = FakeRettighetsTypeRepository()
        val diagnoseRepository = FakeDiagnoseRepository()
        val hendelsesService = konstruerHendelsesService(
            sakRepository,
            diagnoseRepository,
            behandlingRepository,
            meldekortRepository,
            skjermingService,
            rettighetstypeperiodeRepository,
            hendelsePublisher,
        )

        val sak = Sak(
            saksnummer = Saksnummer("ABCDE"),
            person = Person(no.nav.aap.statistikk.person.Ident("123")),
            sistOppdatert = LocalDateTime.now(),
        )
        sakRepository.settInnSak(sak)

        val relatertUUID = UUID.randomUUID()
        behandlingRepository.opprettBehandling(
            Behandling(
                referanse = relatertUUID,
                sak = sak,
                typeBehandling = TypeBehandling.Førstegangsbehandling,
                opprettetTid = LocalDateTime.now().minusWeeks(4),
                årsakTilOpprettelse = DomeneÅrsakTilOpprettelse.SØKNAD,
                tilstand = BehandlingTilstand(
                    status = BehandlingStatus.AVSLUTTET,
                    mottattTid = LocalDateTime.now().minusWeeks(4).truncatedTo(ChronoUnit.SECONDS),
                    versjon = Versjon(
                        verdi = "1111",
                    ),
                    søknadsformat = SøknadsFormat.PAPIR,
                ),
            ),
        )

        val behandlingReferanse = UUID.randomUUID()
        hendelsesService.prosesserNyHendelse(
            StoppetBehandling(
                saksnummer = "1234",
                behandlingReferanse = behandlingReferanse,
                behandlingOpprettetTidspunkt = LocalDateTime.now(clock),
                behandlingStatus = Status.OPPRETTET,
                behandlingType = Revurdering,
                ident = "234",
                versjon = "dsad",
                avklaringsbehov = listOf(
                    AvklaringsbehovHendelseDto(
                        avklaringsbehovDefinisjon = Definisjon.AVKLAR_SYKDOM,
                        status = no.nav.aap.behandlingsflyt.kontrakt.avklaringsbehov.Status.OPPRETTET,
                        endringer = listOf(
                            EndringDTO(
                                status = no.nav.aap.behandlingsflyt.kontrakt.avklaringsbehov.Status.OPPRETTET,
                                tidsstempel = LocalDateTime.now(),
                                endretAv = "Fredrik",
                            ),
                        ),
                    ),
                ),
                mottattTid = LocalDateTime.now().minusDays(1),
                sakStatus = no.nav.aap.behandlingsflyt.kontrakt.sak.Status.UTREDES,
                hendelsesTidspunkt = LocalDateTime.now(),
                relatertBehandling = relatertUUID,
                vurderingsbehov = listOf(Vurderingsbehov.SØKNAD),
                årsakTilOpprettelse = ÅrsakTilOpprettelse.SØKNAD,
            ),
        )

        val uthentet = behandlingRepository.hentMedHistorikk(behandlingReferanse)
        assertThat(uthentet).isNotNull()
        assertThat(uthentet?.årsakTilOpprettelse).isEqualTo(DomeneÅrsakTilOpprettelse.SØKNAD)
        assertThat(uthentet!!.relatertBehandlingId).isNotNull()

        assertThat(hendelsePublisher.hendelser)
            .hasSize(1)
            .containsExactly(StatistikkHendelse.SakstatistikkSkalLagres(uthentet.id!!))

        assertThat(hendelseLagretCounter.count()).isEqualTo(1.0)
        assertThat(
            simpleMeterRegistry.nyBehandlingOpprettet(TypeBehandling.Førstegangsbehandling).count(),
        ).isEqualTo(0.0) // Fordi behandlingen allerede eksisterer
    }

    private fun konstruerHendelsesService(
        sakRepository: FakeSakRepository,
        diagnoseRepository: FakeDiagnoseRepository,
        behandlingRepository: FakeBehandlingRepository,
        meldekortRepository: IMeldekortRepository,
        skjermingService: SkjermingService,
        rettighetstypeperiodeRepository: FakeRettighetsTypeRepository,
        hendelsePublisher: FakeHendelsePublisher = FakeHendelsePublisher(),
    ): HendelsesService {
        val vilkårsresultatRepository = FakeVilkårsResultatRepository()
        val tilkjentYtelseRepository = FakeTilkjentYtelseRepository()
        val beregningsgrunnlagRepository = FakeBeregningsgrunnlagRepository()
        val behandlingService = BehandlingService(behandlingRepository, skjermingService)
        return HendelsesService(
            sakService = SakService(sakRepository),
            avsluttetBehandlingService = AvsluttetBehandlingService(
                tilkjentYtelseRepository = tilkjentYtelseRepository,
                beregningsgrunnlagRepository = beregningsgrunnlagRepository,
                vilkårsResultatRepository = vilkårsresultatRepository,
                diagnoseRepository = diagnoseRepository,
                diagnosePerioderRepository = FakeDiagnosePerioderRepository(),
                rettighetstypeperiodeRepository = rettighetstypeperiodeRepository,
                arbeidsopptrappingperioderRepository = FakeArbeidsopptrappingRepository(),
                institusjonsoppholdRepository = FakeInstitusjonsoppholdRepository(),
                hendelsePublisher = hendelsePublisher,
                fritaksvurderingRepository = FakeFritaksvurderingRepository(),
                behandlingService = behandlingService,
                vedtattStansOpphørRepository = FakeVedtattStansOpphørRepository(),
                samordningRepository = FakeSamordningRepository(),
            ),
            personService = PersonService(FakePersonRepository(), FakePdlGateway()),
            hendelsePublisher = hendelsePublisher,
            behandlingService = behandlingService,
            meldekortRepository = meldekortRepository,
        )
    }

    @Test
    fun `teller opprettet behandling`() {
        val currentInstant = Instant.now()
        val clock = Clock.fixed(currentInstant, ZoneId.of("Europe/Oslo"))
        val behandlingRepository = FakeBehandlingRepository()
        val simpleMeterRegistry = SimpleMeterRegistry()
        PrometheusProvider.prometheus = simpleMeterRegistry
        val hendelseLagretCounter = simpleMeterRegistry.hendelseLagret()
        val sakRepository = FakeSakRepository()
        val skjermingService = SkjermingService(FakePdlGateway(emptyMap()))

        val rettighetstypeperiodeRepository = FakeRettighetsTypeRepository()
        val hendelsesService = konstruerHendelsesService(
            sakRepository,
            FakeDiagnoseRepository(),
            behandlingRepository,
            FakeMeldekortRepository(),
            skjermingService,
            rettighetstypeperiodeRepository,
        )

        hendelsesService.prosesserNyHendelse(
            StoppetBehandling(
                saksnummer = "1234",
                behandlingReferanse = UUID.randomUUID(),
                behandlingOpprettetTidspunkt = LocalDateTime.now(clock),
                behandlingStatus = Status.OPPRETTET,
                behandlingType = Førstegangsbehandling,
                ident = "234",
                versjon = "dsad",
                avklaringsbehov = listOf(
                    AvklaringsbehovHendelseDto(
                        avklaringsbehovDefinisjon = Definisjon.AVKLAR_SYKDOM,
                        status = no.nav.aap.behandlingsflyt.kontrakt.avklaringsbehov.Status.OPPRETTET,
                        endringer = listOf(
                            EndringDTO(
                                status = no.nav.aap.behandlingsflyt.kontrakt.avklaringsbehov.Status.OPPRETTET,
                                tidsstempel = LocalDateTime.now(),
                                endretAv = "Fredrik",
                            ),
                        ),
                    ),
                ),
                mottattTid = LocalDateTime.now().minusDays(1),
                sakStatus = no.nav.aap.behandlingsflyt.kontrakt.sak.Status.UTREDES,
                hendelsesTidspunkt = LocalDateTime.now(),
                vurderingsbehov = listOf(Vurderingsbehov.SØKNAD),
                årsakTilOpprettelse = ÅrsakTilOpprettelse.SØKNAD,
            ),
        )

        assertThat(hendelseLagretCounter.count()).isEqualTo(1.0)
        assertThat(
            simpleMeterRegistry.nyBehandlingOpprettet(TypeBehandling.Førstegangsbehandling).count(),
        ).isEqualTo(1.0) // Fordi behandlingen allerede eksisterer
    }
}
