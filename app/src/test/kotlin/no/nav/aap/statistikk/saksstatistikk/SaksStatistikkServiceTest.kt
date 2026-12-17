package no.nav.aap.statistikk.saksstatistikk

import io.mockk.mockk
import no.nav.aap.behandlingsflyt.kontrakt.avklaringsbehov.Definisjon
import no.nav.aap.behandlingsflyt.kontrakt.behandling.TypeBehandling
import no.nav.aap.behandlingsflyt.kontrakt.behandling.ÅrsakTilOpprettelse
import no.nav.aap.behandlingsflyt.kontrakt.hendelse.AvklaringsbehovHendelseDto
import no.nav.aap.behandlingsflyt.kontrakt.hendelse.EndringDTO
import no.nav.aap.behandlingsflyt.kontrakt.statistikk.StoppetBehandling
import no.nav.aap.behandlingsflyt.kontrakt.statistikk.Vurderingsbehov
import no.nav.aap.komponenter.dbconnect.transaction
import no.nav.aap.statistikk.avsluttetbehandling.ResultatKode
import no.nav.aap.statistikk.avsluttetbehandling.RettighetsType
import no.nav.aap.statistikk.avsluttetbehandling.RettighetstypePeriode
import no.nav.aap.statistikk.avsluttetbehandling.RettighetstypeperiodeRepository
import no.nav.aap.statistikk.behandling.BehandlingId
import no.nav.aap.statistikk.behandling.BehandlingRepository
import no.nav.aap.statistikk.behandling.SøknadsFormat
import no.nav.aap.statistikk.enhet.Enhet
import no.nav.aap.statistikk.enhet.EnhetRepositoryImpl
import no.nav.aap.statistikk.hendelser.BehandlingService
import no.nav.aap.statistikk.hendelser.HendelsesService
import no.nav.aap.statistikk.meldekort.MeldekortRepository
import no.nav.aap.statistikk.oppgave.BehandlingReferanse
import no.nav.aap.statistikk.oppgave.HendelseType
import no.nav.aap.statistikk.oppgave.Oppgave
import no.nav.aap.statistikk.oppgave.OppgaveHendelse
import no.nav.aap.statistikk.oppgave.OppgaveHendelseRepositoryImpl
import no.nav.aap.statistikk.oppgave.OppgaveRepositoryImpl
import no.nav.aap.statistikk.oppgave.Oppgavestatus
import no.nav.aap.statistikk.person.Ident
import no.nav.aap.statistikk.person.PersonRepository
import no.nav.aap.statistikk.person.PersonService
import no.nav.aap.statistikk.sak.SakRepositoryImpl
import no.nav.aap.statistikk.sak.SakService
import no.nav.aap.statistikk.sak.Saksnummer
import no.nav.aap.statistikk.skjerming.SkjermingService
import no.nav.aap.statistikk.testutils.FakeHendelsePublisher
import no.nav.aap.statistikk.testutils.Postgres
import no.nav.aap.statistikk.testutils.builders.konstruerSakstatistikkService
import no.nav.aap.statistikk.testutils.builders.opprettTestHendelse
import no.nav.aap.statistikk.testutils.builders.opprettTestStoppetBehandling
import no.nav.aap.statistikk.testutils.fakes.FakePdlGateway
import no.nav.aap.verdityper.dokument.Kanal
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.*
import javax.sql.DataSource
import no.nav.aap.behandlingsflyt.kontrakt.avklaringsbehov.Status as AvklaringsbehovStatus
import no.nav.aap.behandlingsflyt.kontrakt.behandling.Status as BehandlingStatus
import no.nav.aap.behandlingsflyt.kontrakt.sak.Status as SakStatus
import no.nav.aap.statistikk.behandling.BehandlingStatus as DomeneBehandlingStatus

class SaksStatistikkServiceTest {
    @Test
    fun `resultat og relatert behandling følger hvert historiske tidspunkt`(@Postgres dataSource: DataSource) {
        val start = LocalDateTime.of(2024, 1, 1, 10, 0)
        val referanse = UUID.randomUUID()
        val relaterteReferanser = List(3) { UUID.randomUUID().toString() }
        val (behandlingId, _) = opprettTestHendelse(
            dataSource,
            referanse,
            Saksnummer("HISTORIKK"),
            status = DomeneBehandlingStatus.OPPRETTET,
            opprettetTidspunkt = start,
            vurderingsbehov = listOf(no.nav.aap.statistikk.behandling.Vurderingsbehov.SØKNAD),
        )
        lagreResultathistorikk(dataSource, behandlingId, start, relaterteReferanser)
        val tekniskTid = start.plusDays(1).withNano(123456000)
        val tidssone = ZoneId.of("America/New_York")
        val clock = Clock.fixed(tekniskTid.atZone(tidssone).toInstant(), tidssone)

        dataSource.transaction { conn ->
            val service = konstruerSakstatistikkService(conn, clock)
            val tidspunkter = (0L..3L).map { start.plusSeconds(it) }
            tidspunkter.forEach { tidspunkt ->
                assertThat(service.lagreSaksstatistikk(behandlingId, tidspunkt)).isEqualTo(SakStatistikkResultat.OK)
            }
            val publiserte = SakstatistikkRepositoryImpl(conn).hentAlleHendelserPåBehandling(referanse)
            assertThat(publiserte.map { it.endretTid }).isEqualTo(tidspunkter)
            assertThat(publiserte.map { it.behandlingStatus })
                .containsExactly("OPPRETTET", "UNDER_BEHANDLING", "IVERKSETTES", "AVSLUTTET")
            assertThat(publiserte.map { it.behandlingResultat })
                .containsExactly(null, null, "AAP_STUDENT", "AAP_STUDENT")
            assertThat(publiserte.map { it.relatertBehandlingUUID }).isEqualTo(listOf(null) + relaterteReferanser)
            assertThat(publiserte.map { it.tekniskTid }).containsOnly(tekniskTid)
            assertThat(service.alleHendelserPåBehandling(behandlingId))
                .isEqualTo(publiserte.map { it.copy(sekvensNummer = null) })
        }
    }

    private fun lagreResultathistorikk(
        dataSource: DataSource,
        behandlingId: BehandlingId,
        start: LocalDateTime,
        relaterteReferanser: List<String>,
    ) {
        dataSource.transaction { conn ->
            val repository = BehandlingRepository(conn)
            val behandling = repository.hentMedHistorikk(behandlingId)
            listOf(
                DomeneBehandlingStatus.UTREDES,
                DomeneBehandlingStatus.IVERKSETTES,
                DomeneBehandlingStatus.AVSLUTTET,
            ).forEachIndexed { index, status ->
                repository.oppdaterBehandling(
                    behandling.copy(
                        hendelser = emptyList(),
                        oppdatertTidspunkt = start.plusSeconds(index + 1L),
                        tilstand = behandling.nåværendeTilstand().copy(
                            status = status,
                            resultat = ResultatKode.INNVILGET,
                            relatertBehandlingReferanse = relaterteReferanser[index],
                        ),
                    ),
                )
            }
            RettighetstypeperiodeRepository(conn).lagre(
                behandling.referanse,
                listOf(
                    RettighetstypePeriode(
                        start.toLocalDate(),
                        start.toLocalDate().plusMonths(1),
                        RettighetsType.STUDENT,
                    ),
                ),
            )
        }
    }

    @Test
    fun `historikk bevarer publiserte tidspunkter og oppgavetildeling uten påfølgende duplikater`(
        @Postgres dataSource: DataSource,
    ) {
        val start = LocalDateTime.of(2024, 1, 1, 10, 0)
        val tekniskTid = start.plusDays(1)
        val clock = Clock.fixed(tekniskTid.toInstant(ZoneOffset.UTC), ZoneOffset.UTC)
        val referanse = lagreHendelser(dataSource, start)
        val behandlingId =
            dataSource.transaction { requireNotNull(BehandlingRepository(it).hentMedHistorikk(referanse)).id() }

        dataSource.transaction {
            val resultat = konstruerSakstatistikkService(it, clock).lagreSaksstatistikk(behandlingId)
            assertThat(resultat).isEqualTo(SakStatistikkResultat.OK)
        }

        val publiserte = dataSource.transaction {
            SakstatistikkRepositoryImpl(it).hentAlleHendelserPåBehandling(referanse)
        }
        assertThat(publiserte.map { it.endretTid }).containsExactly(start, start.plusSeconds(4))

        // Simulerer en tidligere publisert duplikat som skal filtreres bort ved resending.
        dataSource.transaction {
            SakstatistikkRepositoryImpl(it).lagre(publiserte.last().copy(endretTid = start.plusSeconds(5)))
        }

        val alleHendelser = dataSource.transaction {
            konstruerSakstatistikkService(it, clock)
                .alleHendelserPåBehandling(behandlingId, medSnapshotTidspunkter = false)
        }

        assertThat(alleHendelser.map { it.endretTid }).containsExactly(start, start.plusSeconds(4))
        assertThat(alleHendelser.map { it.ansvarligEnhetKode }).containsExactly(null, "0220")
        assertThat(alleHendelser.map { it.saksbehandler }).containsExactly(null, "Z123456")
        assertThat(alleHendelser.map { it.tekniskTid }).containsOnly(tekniskTid)
        assertThat(alleHendelser.last())
            .usingRecursiveComparison()
            .ignoringFields("sekvensNummer")
            .isEqualTo(publiserte.last())

        dataSource.transaction { conn ->
            assertThat(
                konstruerSakstatistikkService(conn, clock)
                    .alleHendelserPåBehandling(behandlingId, medSnapshotTidspunkter = false),
            ).isEqualTo(alleHendelser)
            assertThat(SakstatistikkRepositoryImpl(conn).hentAlleHendelserPåBehandling(referanse).map { it.endretTid })
                .containsExactly(start, start.plusSeconds(4), start.plusSeconds(5))
        }
    }

    @Test
    fun `resending gir eldre rader enheten de hadde da, og ny rad for senere enhetsbytte`(
        @Postgres dataSource: DataSource,
    ) {
        val start = LocalDateTime.of(2024, 1, 1, 10, 0)
        val clock = Clock.fixed(start.plusDays(1).toInstant(ZoneOffset.UTC), ZoneOffset.UTC)
        val referanse = lagreHendelser(dataSource, start)
        val behandlingId =
            dataSource.transaction { requireNotNull(BehandlingRepository(it).hentMedHistorikk(referanse)).id() }
        dataSource.transaction { konstruerSakstatistikkService(it, clock).lagreSaksstatistikk(behandlingId) }
        leggTilOppgaveOppdatert(dataSource, referanse, sendtTid = start.plusSeconds(10), enhet = "2103")

        val alleHendelser = dataSource.transaction {
            konstruerSakstatistikkService(it, clock).alleHendelserPåBehandling(behandlingId)
        }

        assertThat(alleHendelser.single { it.endretTid == start.plusSeconds(4) }.ansvarligEnhetKode).isEqualTo("0220")
        assertThat(alleHendelser.last().endretTid).isEqualTo(start.plusSeconds(10))
        assertThat(alleHendelser.last().ansvarligEnhetKode).isEqualTo("2103")
    }

    @Test
    fun `resending gir enheten oppgaven for gjeldende behov fikk ved opprettelse`(@Postgres dataSource: DataSource) {
        val start = LocalDateTime.of(2024, 1, 1, 10, 0)
        val clock = Clock.fixed(start.plusDays(1).toInstant(ZoneOffset.UTC), ZoneOffset.UTC)
        val referanse = lagreHendelser(dataSource, start)
        val behandlingId =
            dataSource.transaction { requireNotNull(BehandlingRepository(it).hentMedHistorikk(referanse)).id() }
        leggTilOppgaveOppdatert(dataSource, referanse, sendtTid = start.plusSeconds(10), enhet = "2103")

        val alleHendelser = dataSource.transaction {
            konstruerSakstatistikkService(it, clock).alleHendelserPåBehandling(behandlingId)
        }

        // AVKLAR_SYKDOM blir gjeldende på +3 s, og oppgaven opprettes i 0220 på +4 s.
        // Vanlig flyt ville gitt 0220 på +3 s. Enhetsbyttet på +10 s skal ikke gjelde bakover.
        assertThat(alleHendelser.filter { it.endretTid < start.plusSeconds(3) }.map { it.ansvarligEnhetKode })
            .isNotEmpty
            .allMatch { it == null }
        assertThat(alleHendelser.single { it.endretTid == start.plusSeconds(3) }.ansvarligEnhetKode).isEqualTo("0220")
        assertThat(alleHendelser.single { it.endretTid == start.plusSeconds(4) }.ansvarligEnhetKode).isEqualTo("0220")
        assertThat(alleHendelser.last().endretTid).isEqualTo(start.plusSeconds(10))
        assertThat(alleHendelser.last().ansvarligEnhetKode).isEqualTo("2103")
    }

    @Test
    fun `resending bruker ikke oppgave opprettet etter at gjeldende behov er byttet`(@Postgres dataSource: DataSource) {
        val start = LocalDateTime.of(2024, 1, 1, 10, 0)
        val clock = Clock.fixed(start.plusDays(1).toInstant(ZoneOffset.UTC), ZoneOffset.UTC)
        val referanse = lagreHendelser(dataSource, start, avklarSykdomAvsluttes = start.plusNanos(3_500_000_000))
        val behandlingId =
            dataSource.transaction { requireNotNull(BehandlingRepository(it).hentMedHistorikk(referanse)).id() }

        val alleHendelser = dataSource.transaction {
            konstruerSakstatistikkService(it, clock).alleHendelserPåBehandling(behandlingId)
        }

        // AVKLAR_SYKDOM er gjeldende fra +3 s til +3,5 s. Oppgaven opprettes først på +4 s.
        // Uten enhet er raden på +3 s lik raden før, og blir fjernet som duplikat.
        assertThat(alleHendelser.filter { it.endretTid < start.plusSeconds(4) }.map { it.ansvarligEnhetKode })
            .isNotEmpty
            .allMatch { it == null }
    }

    @Test
    fun `skjermet resending bruker ikke senere enhetsbytte på oppgaven`(@Postgres dataSource: DataSource) {
        val start = LocalDateTime.of(2024, 1, 1, 10, 0)
        val clock = Clock.fixed(start.plusDays(1).toInstant(ZoneOffset.UTC), ZoneOffset.UTC)
        val referanse = lagreHendelser(dataSource, start)
        val behandlingId =
            dataSource.transaction { requireNotNull(BehandlingRepository(it).hentMedHistorikk(referanse)).id() }
        leggTilOppgaveOppdatert(dataSource, referanse, sendtTid = start.plusSeconds(10), enhet = "2103")
        val pdl = FakePdlGateway(identerHemmelig = mapOf(Ident("1233456") to true))

        val alleHendelser = dataSource.transaction {
            konstruerSakstatistikkService(it, clock, pdl).alleHendelserPåBehandling(behandlingId)
        }

        assertThat(alleHendelser.filter { it.endretTid < start.plusSeconds(10) }.map { it.ansvarligEnhetKode })
            .isNotEmpty
            .containsOnly("SKJERMET")
        assertThat(alleHendelser.last().endretTid).isEqualTo(start.plusSeconds(10))
        assertThat(alleHendelser.last().ansvarligEnhetKode).isEqualTo("2103")
    }

    @Test
    fun `uten snapshot-tidspunkter sendes bare lagrede tidspunkter på nytt`(@Postgres dataSource: DataSource) {
        val start = LocalDateTime.of(2024, 1, 1, 10, 0)
        val clock = Clock.fixed(start.plusDays(1).toInstant(ZoneOffset.UTC), ZoneOffset.UTC)
        val referanse = lagreHendelser(dataSource, start)
        val behandlingId =
            dataSource.transaction { requireNotNull(BehandlingRepository(it).hentMedHistorikk(referanse)).id() }
        dataSource.transaction { konstruerSakstatistikkService(it, clock).lagreSaksstatistikk(behandlingId) }
        leggTilOppgaveOppdatert(dataSource, referanse, sendtTid = start.plusSeconds(10), enhet = "2103")

        val (utenSnapshots, medSnapshots) = dataSource.transaction {
            val service = konstruerSakstatistikkService(it, clock)
            service.alleHendelserPåBehandling(behandlingId, medSnapshotTidspunkter = false) to
                service.alleHendelserPåBehandling(behandlingId)
        }

        assertThat(utenSnapshots.map { it.endretTid }).containsExactly(start, start.plusSeconds(4))
        assertThat(medSnapshots.map { it.endretTid }).contains(start.plusSeconds(10))
    }

    @Test
    fun `lagret endretTid litt før hendelsen gir tilstanden etter hendelsen`(@Postgres dataSource: DataSource) {
        val start = LocalDateTime.of(2024, 1, 1, 10, 0)
        val clock = Clock.fixed(start.plusDays(1).toInstant(ZoneOffset.UTC), ZoneOffset.UTC)
        val referanse = lagreHendelser(dataSource, start)
        val behandlingId =
            dataSource.transaction { requireNotNull(BehandlingRepository(it).hentMedHistorikk(referanse)).id() }
        val lagretTid = start.plusSeconds(4).minusNanos(5_000_000)
        dataSource.transaction {
            SakstatistikkRepositoryImpl(it).lagre(
                lagTestBQBehandling(behandlingUUID = referanse, endretTid = lagretTid, registrertTid = start),
            )
        }

        val alleHendelser = dataSource.transaction {
            konstruerSakstatistikkService(it, clock)
                .alleHendelserPåBehandling(behandlingId, medSnapshotTidspunkter = false)
        }

        val rad = alleHendelser.single { it.endretTid == lagretTid }
        assertThat(rad.saksbehandler).isEqualTo("Z123456")
        assertThat(rad.ansvarligEnhetKode).isEqualTo("0220")
    }

    @Test
    fun `lagret tidspunkt før første behandlingshendelse bruker første behandlingshendelse`(
        @Postgres dataSource: DataSource,
    ) {
        val start = LocalDateTime.of(2024, 1, 1, 10, 0)
        val clock = Clock.fixed(start.plusDays(1).toInstant(ZoneOffset.UTC), ZoneOffset.UTC)
        val referanse = lagreHendelser(dataSource, start)
        val behandlingId =
            dataSource.transaction { requireNotNull(BehandlingRepository(it).hentMedHistorikk(referanse)).id() }
        val lagretTid = start.minusMinutes(1)
        dataSource.transaction {
            SakstatistikkRepositoryImpl(it).lagre(
                lagTestBQBehandling(
                    behandlingUUID = referanse,
                    endretTid = lagretTid,
                    registrertTid = lagretTid,
                    behandlingStatus = "GAMMEL",
                ),
            )
        }

        val alleHendelser = dataSource.transaction {
            konstruerSakstatistikkService(it, clock)
                .alleHendelserPåBehandling(behandlingId, medSnapshotTidspunkter = false)
        }

        assertThat(alleHendelser.single().endretTid).isEqualTo(lagretTid)
        assertThat(alleHendelser.single().behandlingStatus).isEqualTo("UNDER_BEHANDLING")
    }

    private fun leggTilOppgaveOppdatert(
        dataSource: DataSource,
        referanse: UUID,
        sendtTid: LocalDateTime,
        enhet: String,
    ) {
        dataSource.transaction {
            OppgaveHendelseRepositoryImpl(it).lagreHendelse(
                OppgaveHendelse(
                    hendelse = HendelseType.OPPDATERT,
                    oppgaveId = 1L,
                    mottattTidspunkt = sendtTid,
                    behandlingRef = referanse,
                    enhet = enhet,
                    avklaringsbehovKode = Definisjon.AVKLAR_SYKDOM.kode.name,
                    status = Oppgavestatus.OPPRETTET,
                    reservertAv = "Z123456",
                    reservertTidspunkt = sendtTid,
                    opprettetTidspunkt = sendtTid,
                    endretTidspunkt = sendtTid,
                    sendtTid = sendtTid,
                    versjon = 2L,
                ),
            )
        }
    }

    @Test
    fun `lagreBQBehandling skal bumpe endretTid slik at ny hendelse alltid har høyere endretTid enn forrige`(
        @Postgres dataSource: DataSource,
    ) {
        val behandlingReferanse = UUID.randomUUID()
        val behandlingsflytTid = LocalDateTime.of(2024, 1, 1, 10, 0, 0)
        val oppgaveSendtTid = behandlingsflytTid.plusSeconds(1) // oppgave ankommer ETTER behandling

        dataSource.transaction { conn ->
            val hendelsesService = HendelsesService(
                sakService = SakService(SakRepositoryImpl(conn)),
                avsluttetBehandlingService = mockk(relaxed = true),
                personService = PersonService(PersonRepository(conn), FakePdlGateway()),
                meldekortRepository = MeldekortRepository(conn),
                hendelsePublisher = FakeHendelsePublisher(),
                behandlingService = BehandlingService(
                    BehandlingRepository(conn),
                    SkjermingService(FakePdlGateway(emptyMap())),
                ),
            )

            hendelsesService.prosesserNyHendelse(
                StoppetBehandling(
                    saksnummer = "CCCC",
                    sakStatus = SakStatus.UTREDES,
                    behandlingReferanse = behandlingReferanse,
                    relatertBehandling = null,
                    behandlingOpprettetTidspunkt = behandlingsflytTid,
                    mottattTid = behandlingsflytTid,
                    behandlingStatus = BehandlingStatus.UTREDES,
                    behandlingType = TypeBehandling.Førstegangsbehandling,
                    soknadsFormat = Kanal.DIGITAL,
                    ident = "1234567891",
                    versjon = "1",
                    vurderingsbehov = listOf(Vurderingsbehov.VURDER_RETTIGHETSPERIODE),
                    årsakTilOpprettelse = ÅrsakTilOpprettelse.SØKNAD,
                    avklaringsbehov = listOf(
                        AvklaringsbehovHendelseDto(
                            avklaringsbehovDefinisjon = Definisjon.VURDER_RETTIGHETSPERIODE,
                            status = AvklaringsbehovStatus.OPPRETTET,
                            endringer = listOf(
                                EndringDTO(
                                    status = AvklaringsbehovStatus.OPPRETTET,
                                    tidsstempel = behandlingsflytTid,
                                    endretAv = "system",
                                ),
                            ),
                        ),
                    ),
                    hendelsesTidspunkt = behandlingsflytTid,
                    avsluttetBehandling = null,
                    identerForSak = listOf("1234567891"),
                ),
            )

            // Oppgave ankommer ETTER behandlingsflyt-hendelsen
            val oppgaveIdentifikator = 99L
            val person = PersonRepository(conn).hentPerson(no.nav.aap.statistikk.person.Ident("1234567891"))!!
            val enhetId = EnhetRepositoryImpl(conn).lagreEnhet(Enhet(null, "4491"))
            OppgaveRepositoryImpl(conn).lagreOppgave(
                Oppgave(
                    identifikator = oppgaveIdentifikator,
                    avklaringsbehov = Definisjon.VURDER_RETTIGHETSPERIODE.kode.name,
                    enhet = Enhet(enhetId, "4491"),
                    person = person,
                    status = Oppgavestatus.OPPRETTET,
                    opprettetTidspunkt = oppgaveSendtTid,
                    behandlingReferanse = BehandlingReferanse(referanse = behandlingReferanse),
                    hendelser = emptyList(),
                ),
            )
            OppgaveHendelseRepositoryImpl(conn).lagreHendelse(
                OppgaveHendelse(
                    hendelse = HendelseType.OPPRETTET,
                    oppgaveId = oppgaveIdentifikator,
                    mottattTidspunkt = oppgaveSendtTid,
                    personIdent = "1234567891",
                    saksnummer = "CCCC",
                    behandlingRef = behandlingReferanse,
                    enhet = "4491",
                    avklaringsbehovKode = Definisjon.VURDER_RETTIGHETSPERIODE.kode.name,
                    status = Oppgavestatus.OPPRETTET,
                    reservertAv = null,
                    reservertTidspunkt = null,
                    opprettetTidspunkt = oppgaveSendtTid,
                    endretAv = null,
                    endretTidspunkt = null,
                    sendtTid = oppgaveSendtTid,
                    versjon = 1L,
                ),
            )

            val behandlingId = BehandlingRepository(conn).hentMedHistorikk(behandlingReferanse)!!.id()
            val service = konstruerSakstatistikkService(conn)

            // Simuler oppgave-trigget jobb: lagrer UTREDES-tilstand med endretTid = oppgaveSendtTid
            service.lagreSaksstatistikk(behandlingId)

            val utredesRad = SakstatistikkRepositoryImpl(conn)
                .hentAlleHendelserPåBehandling(behandlingReferanse).last()
            assertThat(utredesRad.endretTid).isEqualTo(oppgaveSendtTid)

            // Simuler behandling-trigget jobb: AVSLUTTET med samme beregnede endretTid
            // (begge bruker oppgavens sendtTid) → skal bumpes til oppgaveSendtTid + 1000ns
            service.lagreBQBehandling(utredesRad.copy(behandlingStatus = "AVSLUTTET"))

            val alleRader = SakstatistikkRepositoryImpl(conn).hentAlleHendelserPåBehandling(behandlingReferanse)
            assertThat(alleRader.last().behandlingStatus)
                .describedAs("AVSLUTTET skal komme sist")
                .isEqualTo("AVSLUTTET")
            assertThat(alleRader.last().endretTid)
                .describedAs("AVSLUTTET skal ha høyere endretTid enn UTREDES etter bump")
                .isEqualTo(oppgaveSendtTid.plusNanos(1000))
        }
    }

    @Test
    fun `lagreBQBehandling skal lagre hendelse med eldre endretTid på riktig historisk posisjon`(
        @Postgres dataSource: DataSource,
    ) {
        val behandlingReferanse = UUID.randomUUID()
        val behandlingsflytTid = LocalDateTime.of(2024, 1, 1, 10, 0, 0)
        val oppgaveSendtTid = behandlingsflytTid.plusSeconds(5)

        dataSource.transaction { conn ->
            val hendelsesService = HendelsesService(
                sakService = SakService(SakRepositoryImpl(conn)),
                avsluttetBehandlingService = mockk(relaxed = true),
                personService = PersonService(PersonRepository(conn), FakePdlGateway()),
                meldekortRepository = MeldekortRepository(conn),
                hendelsePublisher = FakeHendelsePublisher(),
                behandlingService = BehandlingService(
                    BehandlingRepository(conn),
                    SkjermingService(FakePdlGateway(emptyMap())),
                ),
            )

            hendelsesService.prosesserNyHendelse(
                StoppetBehandling(
                    saksnummer = "EEEE",
                    sakStatus = SakStatus.UTREDES,
                    behandlingReferanse = behandlingReferanse,
                    relatertBehandling = null,
                    behandlingOpprettetTidspunkt = behandlingsflytTid,
                    mottattTid = behandlingsflytTid,
                    behandlingStatus = BehandlingStatus.UTREDES,
                    behandlingType = TypeBehandling.Førstegangsbehandling,
                    soknadsFormat = Kanal.DIGITAL,
                    ident = "1234567893",
                    versjon = "1",
                    vurderingsbehov = listOf(Vurderingsbehov.VURDER_RETTIGHETSPERIODE),
                    årsakTilOpprettelse = ÅrsakTilOpprettelse.SØKNAD,
                    avklaringsbehov = listOf(
                        AvklaringsbehovHendelseDto(
                            avklaringsbehovDefinisjon = Definisjon.VURDER_RETTIGHETSPERIODE,
                            status = AvklaringsbehovStatus.OPPRETTET,
                            endringer = listOf(
                                EndringDTO(
                                    status = AvklaringsbehovStatus.OPPRETTET,
                                    tidsstempel = behandlingsflytTid,
                                    endretAv = "system",
                                ),
                            ),
                        ),
                    ),
                    hendelsesTidspunkt = behandlingsflytTid,
                    avsluttetBehandling = null,
                    identerForSak = listOf("1234567893"),
                ),
            )

            val enhetId = EnhetRepositoryImpl(conn).lagreEnhet(Enhet(null, "4491"))
            OppgaveRepositoryImpl(conn).lagreOppgave(
                Oppgave(
                    identifikator = 88L,
                    avklaringsbehov = Definisjon.VURDER_RETTIGHETSPERIODE.kode.name,
                    enhet = Enhet(enhetId, "4491"),
                    person = PersonRepository(conn).hentPerson(no.nav.aap.statistikk.person.Ident("1234567893"))!!,
                    status = Oppgavestatus.OPPRETTET,
                    opprettetTidspunkt = oppgaveSendtTid,
                    behandlingReferanse = BehandlingReferanse(referanse = behandlingReferanse),
                    hendelser = emptyList(),
                ),
            )
            OppgaveHendelseRepositoryImpl(conn).lagreHendelse(
                OppgaveHendelse(
                    hendelse = HendelseType.OPPRETTET,
                    oppgaveId = 88L,
                    mottattTidspunkt = oppgaveSendtTid,
                    personIdent = "1234567893",
                    saksnummer = "EEEE",
                    behandlingRef = behandlingReferanse,
                    enhet = "4491",
                    avklaringsbehovKode = Definisjon.VURDER_RETTIGHETSPERIODE.kode.name,
                    status = Oppgavestatus.OPPRETTET,
                    reservertAv = null,
                    reservertTidspunkt = null,
                    opprettetTidspunkt = oppgaveSendtTid,
                    endretAv = null,
                    endretTidspunkt = null,
                    sendtTid = oppgaveSendtTid,
                    versjon = 1L,
                ),
            )

            val behandlingId = BehandlingRepository(conn).hentMedHistorikk(behandlingReferanse)!!.id()
            val service = konstruerSakstatistikkService(conn)

            // Lagre hendelser for behandlingen (OPPRETTET + UNDER_BEHANDLING med endretTid = oppgaveSendtTid)
            service.lagreSaksstatistikk(behandlingId)

            // Hent siste rad — dette er den "nyere" hendelsen vi vil bevare som gjeldende tilstand
            val nyesteRad = SakstatistikkRepositoryImpl(conn)
                .hentAlleHendelserPåBehandling(behandlingReferanse).last()

            // Simuler forsinket retry-jobb: hendelse med eldre endretTid (mellom OPPRETTET og UNDER_BEHANDLING)
            // og annen enhet (ikke duplikat av eksisterende rader).
            val stalTidspunkt = behandlingsflytTid.plusSeconds(2)
            val forsinketHendelse = nyesteRad.copy(
                ansvarligEnhetKode = "ANNEN_ENHET",
                endretTid = stalTidspunkt,
            )
            service.lagreBQBehandling(forsinketHendelse)

            val alleRaderSortert = SakstatistikkRepositoryImpl(conn)
                .hentAlleHendelserPåBehandling(behandlingReferanse)
                .sortedBy { it.endretTid }

            // Forsinket hendelse skal lagres med sin opprinnelige endretTid
            assertThat(alleRaderSortert.any { it.endretTid == stalTidspunkt && it.ansvarligEnhetKode == "ANNEN_ENHET" })
                .describedAs("Forsinket hendelse skal være lagret med opprinnelig endretTid")
                .isTrue()
            // Gjeldende tilstand (høyeste endretTid) skal fortsatt være den nyeste hendelsen
            assertThat(alleRaderSortert.last().endretTid)
                .describedAs("Nyeste rad skal fortsatt ha oppgaveSendtTid som endretTid")
                .isEqualTo(oppgaveSendtTid)
        }
    }

    @Test
    fun `lagreBQBehandling er idempotent for forsinket hendelse som kjøres to ganger`(
        @Postgres dataSource: DataSource,
    ) {
        val behandlingUUID = UUID.randomUUID()
        val t2 = LocalDateTime.of(2024, 1, 1, 10, 0, 10)
        val t0 = t2.minusSeconds(8) // stale: eldre enn t2

        dataSource.transaction { conn ->
            val service = konstruerSakstatistikkService(conn)
            val repo = SakstatistikkRepositoryImpl(conn)

            // T2: første hendelse (inngangshendelse — registrertTid == endretTid → ingen ekstra OPPRETTET-rad)
            val nyesteHendelse = lagTestBQBehandling(
                behandlingUUID = behandlingUUID,
                endretTid = t2,
                registrertTid = t2,
                behandlingStatus = "UNDER_BEHANDLING",
            )
            service.lagreBQBehandling(nyesteHendelse)

            // T0: forsinket retry-jobb med eldre endretTid og ulik status
            val forsinketHendelse = lagTestBQBehandling(
                behandlingUUID = behandlingUUID,
                endretTid = t0,
                registrertTid = t2,
                behandlingStatus = "AVSLUTTET",
            )
            service.lagreBQBehandling(forsinketHendelse) // første gang: lagres

            val antallEtterFørsteRetry = repo.hentAlleHendelserPåBehandling(behandlingUUID).size

            service.lagreBQBehandling(forsinketHendelse) // andre gang: skal hoppes over

            val alleRader = repo.hentAlleHendelserPåBehandling(behandlingUUID)
            assertThat(alleRader)
                .describedAs("Gjentagende retry skal ikke lagre dobbel rad")
                .hasSize(antallEtterFørsteRetry)
            assertThat(alleRader.any { it.endretTid == t0 && it.behandlingStatus == "AVSLUTTET" })
                .describedAs("Forsinket hendelse skal ha blitt lagret med opprinnelig endretTid")
                .isTrue()
            assertThat(alleRader.maxBy { it.endretTid }.endretTid)
                .describedAs("Gjeldende tilstand skal fortsatt være t2")
                .isEqualTo(t2)
        }
    }

    @Test
    fun `lagreBQBehandling skal ikke lagre ikke-avsluttet med samme endretTid etter avsluttet`(
        @Postgres dataSource: DataSource,
    ) {
        val behandlingUUID = UUID.randomUUID()
        val t0 = LocalDateTime.of(2024, 1, 1, 10, 0, 0)

        dataSource.transaction { conn ->
            val service = konstruerSakstatistikkService(conn)
            val repo = SakstatistikkRepositoryImpl(conn)

            val avsluttet = lagTestBQBehandling(
                behandlingUUID = behandlingUUID,
                endretTid = t0,
                registrertTid = t0,
                behandlingStatus = "AVSLUTTET",
            )
            service.lagreBQBehandling(avsluttet)

            val underBehandlingMedSammeTid = avsluttet.copy(
                behandlingStatus = "UNDER_BEHANDLING",
                ansvarligEnhetKode = "0401",
            )
            service.lagreBQBehandling(underBehandlingMedSammeTid)

            val alleRader = repo.hentAlleHendelserPåBehandling(behandlingUUID)
            assertThat(alleRader)
                .describedAs("Ikke-avsluttet hendelse skal ikke lagres etter AVSLUTTET med samme endretTid")
                .hasSize(1)
            assertThat(alleRader.single().behandlingStatus)
                .describedAs("AVSLUTTET skal forbli siste og eneste rad")
                .isEqualTo("AVSLUTTET")
            assertThat(alleRader.single().endretTid).isEqualTo(t0)
        }
    }

    @Test
    fun `lagreBQBehandling skal lagre avsluttet med samme endretTid når payload er forskjellig`(
        @Postgres dataSource: DataSource,
    ) {
        val behandlingUUID = UUID.randomUUID()
        val t0 = LocalDateTime.of(2024, 1, 1, 10, 0, 0)

        dataSource.transaction { conn ->
            val service = konstruerSakstatistikkService(conn)
            val repo = SakstatistikkRepositoryImpl(conn)

            val førsteAvsluttet = lagTestBQBehandling(
                behandlingUUID = behandlingUUID,
                endretTid = t0,
                registrertTid = t0,
                behandlingStatus = "AVSLUTTET",
            )
            service.lagreBQBehandling(førsteAvsluttet)

            val andreAvsluttetMedSammeTid = førsteAvsluttet.copy(
                saksbehandler = "Z12345",
                ansvarligEnhetKode = "0401",
            )
            service.lagreBQBehandling(andreAvsluttetMedSammeTid)

            val alleRader = repo.hentAlleHendelserPåBehandling(behandlingUUID)
                .sortedBy { it.endretTid }

            assertThat(alleRader)
                .describedAs("AVSLUTTET med ulik payload og samme endretTid skal lagres som ny rad")
                .hasSize(2)
            assertThat(alleRader.map { it.behandlingStatus })
                .containsExactly("AVSLUTTET", "AVSLUTTET")
            assertThat(alleRader.last().endretTid)
                .describedAs("Ny AVSLUTTET-rad med samme endretTid skal bumpes med 1000ns")
                .isEqualTo(t0.plusNanos(1000))
            assertThat(alleRader.last().ansvarligEnhetKode).isEqualTo("0401")
            assertThat(alleRader.last().saksbehandler).isEqualTo("Z12345")
        }
    }

    @Test
    fun `retry etter ManglerEnhet ser allerede lagret rad som duplikat og lagrer ikke på nytt`(
        @Postgres dataSource: DataSource,
    ) {
        val behandlingReferanse = UUID.randomUUID()
        val behandlingsflytTid = LocalDateTime.of(2024, 1, 1, 10, 0, 0)
        val oppgaveSendtTid = behandlingsflytTid.plusSeconds(5)

        dataSource.transaction { conn ->
            val hendelsesService = HendelsesService(
                sakService = SakService(SakRepositoryImpl(conn)),
                avsluttetBehandlingService = mockk(relaxed = true),
                personService = PersonService(PersonRepository(conn), FakePdlGateway()),
                meldekortRepository = MeldekortRepository(conn),
                hendelsePublisher = FakeHendelsePublisher(),
                behandlingService = BehandlingService(
                    BehandlingRepository(conn),
                    SkjermingService(FakePdlGateway(emptyMap())),
                ),
            )

            hendelsesService.prosesserNyHendelse(
                StoppetBehandling(
                    saksnummer = "DDDD",
                    sakStatus = SakStatus.UTREDES,
                    behandlingReferanse = behandlingReferanse,
                    relatertBehandling = null,
                    behandlingOpprettetTidspunkt = behandlingsflytTid,
                    mottattTid = behandlingsflytTid,
                    behandlingStatus = BehandlingStatus.UTREDES,
                    behandlingType = TypeBehandling.Førstegangsbehandling,
                    soknadsFormat = Kanal.DIGITAL,
                    ident = "1234567892",
                    versjon = "1",
                    vurderingsbehov = listOf(Vurderingsbehov.VURDER_RETTIGHETSPERIODE),
                    årsakTilOpprettelse = ÅrsakTilOpprettelse.SØKNAD,
                    avklaringsbehov = listOf(
                        AvklaringsbehovHendelseDto(
                            avklaringsbehovDefinisjon = Definisjon.VURDER_RETTIGHETSPERIODE,
                            status = AvklaringsbehovStatus.OPPRETTET,
                            endringer = listOf(
                                EndringDTO(
                                    status = AvklaringsbehovStatus.OPPRETTET,
                                    tidsstempel = behandlingsflytTid,
                                    endretAv = "system",
                                ),
                            ),
                        ),
                    ),
                    hendelsesTidspunkt = behandlingsflytTid,
                    avsluttetBehandling = null,
                    identerForSak = listOf("1234567892"),
                ),
            )

            val oppgaveIdentifikator = 77L
            val person = PersonRepository(conn).hentPerson(no.nav.aap.statistikk.person.Ident("1234567892"))!!
            val enhetId = EnhetRepositoryImpl(conn).lagreEnhet(Enhet(null, "4491"))
            OppgaveRepositoryImpl(conn).lagreOppgave(
                Oppgave(
                    identifikator = oppgaveIdentifikator,
                    avklaringsbehov = Definisjon.VURDER_RETTIGHETSPERIODE.kode.name,
                    enhet = Enhet(enhetId, "4491"),
                    person = person,
                    status = Oppgavestatus.OPPRETTET,
                    opprettetTidspunkt = oppgaveSendtTid,
                    behandlingReferanse = BehandlingReferanse(referanse = behandlingReferanse),
                    hendelser = emptyList(),
                ),
            )
            OppgaveHendelseRepositoryImpl(conn).lagreHendelse(
                OppgaveHendelse(
                    hendelse = HendelseType.OPPRETTET,
                    oppgaveId = oppgaveIdentifikator,
                    mottattTidspunkt = oppgaveSendtTid,
                    personIdent = "1234567892",
                    saksnummer = "DDDD",
                    behandlingRef = behandlingReferanse,
                    enhet = "4491",
                    avklaringsbehovKode = Definisjon.VURDER_RETTIGHETSPERIODE.kode.name,
                    status = Oppgavestatus.OPPRETTET,
                    reservertAv = null,
                    reservertTidspunkt = null,
                    opprettetTidspunkt = oppgaveSendtTid,
                    endretAv = null,
                    endretTidspunkt = null,
                    sendtTid = oppgaveSendtTid,
                    versjon = 1L,
                ),
            )

            val behandlingId = BehandlingRepository(conn).hentMedHistorikk(behandlingReferanse)!!.id()
            val service = konstruerSakstatistikkService(conn)

            // Oppgave-trigget jobb lagrer korrekt tilstand
            service.lagreSaksstatistikk(behandlingId)
            val raderEtterFørsteKall =
                SakstatistikkRepositoryImpl(conn).hentAlleHendelserPåBehandling(behandlingReferanse).size

            // Retry (simulert) kaller lagreSaksstatistikk igjen med nåværende tilstand
            // → skal se raden som duplikat og ikke lagre på nytt
            service.lagreSaksstatistikk(behandlingId)

            val alleRader = SakstatistikkRepositoryImpl(conn).hentAlleHendelserPåBehandling(behandlingReferanse)
            assertThat(alleRader)
                .describedAs("Retryen skal ikke lagre en ekstra rad")
                .hasSize(raderEtterFørsteKall)
        }
    }

    companion object {

        fun lagreHendelser(
            dataSource: DataSource,
            baseTid: LocalDateTime = LocalDateTime.of(2024, 1, 1, 10, 0),
            avklarSykdomAvsluttes: LocalDateTime? = null,
        ): UUID {
            val behandlingReferanse = UUID.randomUUID()
            val førsteBehov = AvklaringsbehovHendelseDto(
                avklaringsbehovDefinisjon = Definisjon.VURDER_RETTIGHETSPERIODE,
                status = AvklaringsbehovStatus.OPPRETTET,
                endringer = listOf(
                    EndringDTO(
                        status = AvklaringsbehovStatus.OPPRETTET,
                        tidsstempel = baseTid.plusSeconds(1),
                        endretAv = "Bork",
                    ),
                ),
            )
            val førsteHendelse = opprettTestStoppetBehandling(
                behandlingReferanse = behandlingReferanse,
                behandlingOpprettetTidspunkt = baseTid,
                hendelsesTidspunkt = baseTid.plusSeconds(1),
                mottattTid = baseTid,
                saksnummer = "AAAA",
                behandlingStatus = BehandlingStatus.UTREDES,
                ident = "1233456",
                avklaringsbehov = listOf(førsteBehov),
            )

            dataSource.transaction {
                val hendelsesService = HendelsesService(
                    sakService = SakService(SakRepositoryImpl(it)),
                    // mockk fordi irrelevant for denne testen
                    avsluttetBehandlingService = mockk(relaxed = true),
                    personService = PersonService(PersonRepository(it), FakePdlGateway()),
                    meldekortRepository = MeldekortRepository(it),
                    hendelsePublisher = FakeHendelsePublisher(),
                    behandlingService = BehandlingService(
                        BehandlingRepository(it),
                        SkjermingService(FakePdlGateway(emptyMap())),
                    ),
                )

                hendelsesService.prosesserNyHendelse(førsteHendelse)
                val førsteBehovAvsluttet = førsteBehov.copy(
                    status = AvklaringsbehovStatus.AVSLUTTET,
                    endringer = førsteBehov.endringer + EndringDTO(
                        status = AvklaringsbehovStatus.AVSLUTTET,
                        tidsstempel = baseTid.plusSeconds(3),
                        endretAv = "Bork",
                    ),
                )
                val avklarSykdom = AvklaringsbehovHendelseDto(
                    avklaringsbehovDefinisjon = Definisjon.AVKLAR_SYKDOM,
                    status = AvklaringsbehovStatus.OPPRETTET,
                    endringer = listOf(
                        EndringDTO(
                            status = AvklaringsbehovStatus.OPPRETTET,
                            tidsstempel = baseTid.plusSeconds(3),
                            endretAv = "Bjork",
                        ),
                    ),
                )
                hendelsesService.prosesserNyHendelse(
                    førsteHendelse.copy(
                        avklaringsbehov = listOf(førsteBehovAvsluttet, avklarSykdom),
                        hendelsesTidspunkt = baseTid.plusSeconds(3),
                    ),
                )
                if (avklarSykdomAvsluttes != null) {
                    hendelsesService.prosesserNyHendelse(
                        førsteHendelse.copy(
                            avklaringsbehov = listOf(
                                førsteBehovAvsluttet,
                                avklarSykdom.copy(
                                    status = AvklaringsbehovStatus.AVSLUTTET,
                                    endringer = avklarSykdom.endringer + EndringDTO(
                                        status = AvklaringsbehovStatus.AVSLUTTET,
                                        tidsstempel = avklarSykdomAvsluttes,
                                        endretAv = "Bjork",
                                    ),
                                ),
                            ),
                            hendelsesTidspunkt = avklarSykdomAvsluttes,
                        ),
                    )
                }

                val enhet = Enhet(
                    EnhetRepositoryImpl(it).lagreEnhet(Enhet(null, "0220")),
                    "0220",
                )
                OppgaveRepositoryImpl(it).lagreOppgave(
                    Oppgave(
                        identifikator = 1L,
                        avklaringsbehov = Definisjon.AVKLAR_SYKDOM.kode.name,
                        enhet = enhet,
                        person = requireNotNull(
                            BehandlingRepository(it).hentMedHistorikk(behandlingReferanse),
                        ).sak.person,
                        status = Oppgavestatus.OPPRETTET,
                        opprettetTidspunkt = baseTid.plusSeconds(4),
                        behandlingReferanse = BehandlingReferanse(referanse = behandlingReferanse),
                        hendelser = emptyList(),
                    ),
                )
                OppgaveHendelseRepositoryImpl(it).lagreHendelse(
                    OppgaveHendelse(
                        hendelse = HendelseType.OPPRETTET,
                        oppgaveId = 1L,
                        mottattTidspunkt = baseTid.plusSeconds(4),
                        personIdent = førsteHendelse.ident,
                        saksnummer = førsteHendelse.saksnummer,
                        behandlingRef = behandlingReferanse,
                        enhet = "0220",
                        avklaringsbehovKode = Definisjon.AVKLAR_SYKDOM.kode.name,
                        status = Oppgavestatus.OPPRETTET,
                        reservertAv = "Z123456",
                        reservertTidspunkt = baseTid.plusSeconds(4),
                        opprettetTidspunkt = baseTid.plusSeconds(4),
                        endretAv = "Z123456",
                        endretTidspunkt = baseTid.plusSeconds(4),
                        sendtTid = baseTid.plusSeconds(4),
                        versjon = 1L,
                    ),
                )
            }

            return behandlingReferanse
        }

        fun lagTestBQBehandling(
            behandlingUUID: UUID = UUID.randomUUID(),
            endretTid: LocalDateTime = LocalDateTime.now(),
            registrertTid: LocalDateTime = endretTid,
            behandlingStatus: String = "UNDER_BEHANDLING",
        ) = BQBehandling(
            behandlingUUID = behandlingUUID,
            behandlingType = "FØRSTEGANGSBEHANDLING",
            aktorId = "12345678901",
            saksnummer = "TESTSAKSNR",
            tekniskTid = LocalDateTime.now(),
            registrertTid = registrertTid,
            endretTid = endretTid,
            versjon = "v1",
            mottattTid = registrertTid,
            opprettetAv = "Kelvin",
            ansvarligBeslutter = null,
            søknadsFormat = SøknadsFormat.DIGITAL,
            saksbehandler = null,
            behandlingMetode = BehandlingMetode.MANUELL,
            behandlingStatus = behandlingStatus,
            behandlingÅrsak = "SØKNAD",
            resultatBegrunnelse = null,
            ansvarligEnhetKode = "4491",
            erResending = false,
        )
    }
}
