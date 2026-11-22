package com.ezetik.kjeypapa.pdl.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import com.ezetik.kjeypapa.image.model.Image;
import com.ezetik.kjeypapa.image.service.ImageService;
import com.ezetik.kjeypapa.pdl.model.PdlAccountRequest;
import com.ezetik.kjeypapa.pdl.model.PdlAccountStatusEnum;
import com.ezetik.kjeypapa.pdl.model.PdlIdentityVerification;
import com.ezetik.kjeypapa.pdl.model.PdlIdentityVerificationStatusEnum;
import com.ezetik.kjeypapa.pdl.model.PdlPersonalInfo;
import com.ezetik.kjeypapa.pdl.payload.LivenessChallengeResponse;
import com.ezetik.kjeypapa.pdl.payload.LivenessResultResponse;
import com.ezetik.kjeypapa.pdl.payload.camdigi.CamDigiLivenessRequest;
import com.ezetik.kjeypapa.pdl.repository.PdlAccountRequestRepository;
import com.ezetik.kjeypapa.pdl.repository.PdlIdentityVerificationRepository;
import com.ezetik.kjeypapa.pdl.repository.PdlPersonalInfoRepository;
import com.ezetik.kjeypapa.security.model.User;
import com.ezetik.kjeypapa.security.repository.UserRepository;
import com.ezetik.kjeypapa.security.util.Message;
import com.fasterxml.jackson.databind.ObjectMapper;

/** CamDigi verification: who may start one, and what each reply becomes. */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PdlIdentityVerificationServiceTest {

	@Mock UserRepository users;
	@Mock PasswordEncoder passwordEncoder;
	@Mock PdlAccountRequestRepository requests;
	@Mock PdlPersonalInfoRepository personalRepo;
	@Mock PdlIdentityVerificationRepository attempts;
	@Mock ImageService imageService;
	@Mock SbfGatewayClient sbf;
	@Mock LosSubmitConfig submitConfig;
	@InjectMocks PdlIdentityVerificationService service;

	private static final byte[] NID_JPEG = { (byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 1, 2, 3, 4 };
	private static final String CAPTURE = Base64.getEncoder()
			.encodeToString(new byte[] { (byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 9, 9, 9 });
	private static final ObjectMapper JSON = new ObjectMapper();

	/** CamDX's own example of a good answer (their document, section 2.4). */
	private static final String GOOD = "{\"error\":0,\"message\":\"Successfully\",\"data\":{\"userInfo\":"
			+ "{\"idNumber\":\"110553867\",\"score\":1,\"incorrectFields\":[]},\"livenessScore\":0.9248705,"
			+ "\"faceDocumentScore\":0.94440883,\"faceMoiScore\":0.9769943}}";

	/** A reply with these scores and nothing wrong otherwise. */
	private static String scores(double liveness, double faceDocument, double faceMoi, double info,
			String incorrectFields) {
		return "{\"error\":0,\"message\":\"Successfully\",\"data\":{\"userInfo\":{\"idNumber\":\"110553867\","
				+ "\"score\":" + info + ",\"incorrectFields\":" + incorrectFields + "},\"livenessScore\":" + liveness
				+ ",\"faceDocumentScore\":" + faceDocument + ",\"faceMoiScore\":" + faceMoi + "}}";
	}

	private User user;
	private PdlAccountRequest req;
	private PdlPersonalInfo pi;
	private Image nid;
	private final List<PdlIdentityVerification> saved = new ArrayList<>();

	@BeforeEach
	void setUp() {
		ReflectionTestUtils.setField(service, "enabled", true);
		// BLINK is not a movement CamDigi knows, and is never asked for.
		ReflectionTestUtils.setField(service, "actionPool", "BLINK, turn_left,TURN_RIGHT , NOD");
		ReflectionTestUtils.setField(service, "actionsPerChallenge", 2);
		ReflectionTestUtils.setField(service, "passLiveness", "0.90");
		ReflectionTestUtils.setField(service, "passFaceDocument", "0.85");
		ReflectionTestUtils.setField(service, "passFaceMoi", "0.85");
		ReflectionTestUtils.setField(service, "passInfo", "1");
		ReflectionTestUtils.setField(service, "challengeTtlSeconds", 600L);
		ReflectionTestUtils.setField(service, "maxAttemptsPerDay", 5);
		ReflectionTestUtils.setField(service, "maxBytes", 15L * 1024 * 1024);
		ReflectionTestUtils.setField(service, "timeoutSeconds", 45);

		user = new User();
		user.setId(42);
		user.setUsername("010849001");
		user.setPassword("$stored-hash");
		user.setEnabled(true);
		req = new PdlAccountRequest();
		req.setId(7);
		req.setUser(user);
		req.setStatus(PdlAccountStatusEnum.PENDING);
		pi = new PdlPersonalInfo();
		pi.setIdNo("110553867");
		pi.setDateOfBirth("03/01/1990");
		pi.setGender("M");
		pi.setLatinFamilyName("SET");
		pi.setLatinFirstName("MAKARA");
		pi.setKhmerFamilyName("សិត");
		pi.setKhmerFirstName("មករា");
		pi.setIdIssuedDate("17/03/2025");
		pi.setIdExpiryDate("16/03/2035");
		pi.setNidFrontFileRef("pdl-nid.jpg");
		nid = Image.build();
		nid.setData(NID_JPEG);

		when(users.findByUsername("010849001")).thenReturn(user);
		when(passwordEncoder.matches("secret1", "$stored-hash")).thenReturn(true);
		when(passwordEncoder.encode(anyString())).thenReturn("$dummy-hash");
		when(requests.findByUser_Username("010849001")).thenReturn(Optional.of(req));
		when(requests.findById(7)).thenReturn(Optional.of(req));
		when(personalRepo.findByUser(42)).thenReturn(List.of(pi));
		when(imageService.findByFileName("pdl-nid.jpg")).thenReturn(nid);
		when(attempts.findByAccountRequestIdAndStatus(eq(7), any())).thenReturn(List.of());
		when(attempts.findByAccountRequestIdOrderByIdDesc(7)).thenReturn(List.of());
		when(attempts.countChargeableSince(eq(7), any())).thenReturn(0L);
		when(attempts.claim(any(), any(), any(), any())).thenReturn(1);
		when(attempts.save(any(PdlIdentityVerification.class))).thenAnswer(i -> {
			PdlIdentityVerification v = i.getArgument(0);
			if (v.getId() == null)
				v.setId(100 + saved.size());
			saved.add(v);
			return v;
		});
		when(submitConfig.getDoneBy()).thenReturn("KjeyPapa");
	}

	private Message<LivenessChallengeResponse> challenge() {
		return service.challenge("010849001", "secret1", "203.0.113.9").getBody();
	}

	/** An open challenge, as a previous {@code challenge()} would have stored it. */
	private PdlIdentityVerification open(String challengeId) {
		PdlIdentityVerification v = new PdlIdentityVerification();
		v.setId(55);
		v.setAccountRequestId(7);
		v.setStatus(PdlIdentityVerificationStatusEnum.CHALLENGED);
		v.setChallengeHash(ConsentHash.sha256(challengeId));
		v.setActions("TURN_RIGHT,TURN_LEFT,NOD");
		v.setChallengeExpiresAt(Instant.now().plusSeconds(300));
		when(attempts.findByChallengeHash(ConsentHash.sha256(challengeId))).thenReturn(Optional.of(v));
		return v;
	}

	/** A capture from a phone whose recording is not mirrored, as on Android. */
	private Message<LivenessResultResponse> submit(String challengeId) {
		return service.submit(challengeId, CAPTURE, "video/mp4", false, "203.0.113.9").getBody();
	}

	// --- challenge: who may start one -------------------------------------

	@Test
	@DisplayName("switched off, it says so and touches nothing")
	void offByDefault() {
		ReflectionTestUtils.setField(service, "enabled", false);
		assertThat(challenge().getType()).isEqualTo("NOT_REQUIRED");
		assertThat(submit("anything").getType()).isEqualTo("NOT_REQUIRED");
		verify(users, never()).findByUsername(any());
		verify(attempts, never()).save(any());
	}

	@Test
	@DisplayName("every switch defaults to off in code, not only in the properties file")
	void everySwitchDefaultsOff() throws Exception {
		for (String field : List.of("enabled", "mock", "requiredForApproval")) {
			Value v = PdlIdentityVerificationService.class.getDeclaredField(field).getAnnotation(Value.class);
			assertThat(v.value()).as(field).endsWith(":false}");
		}
	}

	@Test
	@DisplayName("a wrong password and an unknown user get the same answer, after the same BCrypt work")
	void credentialsDoNotRevealAccounts() {
		var wrong = service.challenge("010849001", "guess", "x").getBody();
		when(users.findByUsername("099999999")).thenReturn(null);
		var unknown = service.challenge("099999999", "guess", "x").getBody();

		assertThat(wrong.getType()).isEqualTo("INVALID_CREDENTIALS");
		assertThat(unknown.getType()).isEqualTo("INVALID_CREDENTIALS");
		assertThat(unknown.getMessage()).isEqualTo(wrong.getMessage());
		verify(passwordEncoder).matches("guess", "$stored-hash");
		verify(passwordEncoder).matches("guess", "$dummy-hash");
		verify(attempts, never()).save(any());
	}

	@Test
	@DisplayName("only a PENDING request is verified; an approved or rejected one is not")
	void pendingOnly() {
		req.setStatus(PdlAccountStatusEnum.APPROVED);
		assertThat(challenge().getType()).isEqualTo("NOT_PENDING");
		req.setStatus(PdlAccountStatusEnum.REJECTED);
		assertThat(challenge().getType()).isEqualTo("NOT_PENDING");
	}

	@Test
	@DisplayName("the phone must be verified first")
	void otpFirst() {
		user.setEnabled(false);
		assertThat(challenge().getType()).isEqualTo("OTP_REQUIRED");
	}

	@Test
	@DisplayName("no usable NID image means not eligible — a HEIC the app could not convert included")
	void needsAReadableNidImage() {
		nid.setData(new byte[] { 0, 0, 0, 0x18, 'f', 't', 'y', 'p' }); // HEIC
		assertThat(challenge().getType()).isEqualTo("NOT_ELIGIBLE");
		pi.setNidFrontFileRef(null);
		assertThat(challenge().getType()).isEqualTo("NOT_ELIGIBLE");
	}

	@Test
	@DisplayName("missing identity fields mean not eligible")
	void needsTheIdentity() {
		pi.setKhmerFirstName(" ");
		assertThat(challenge().getType()).isEqualTo("NOT_ELIGIBLE");
	}

	@Test
	@DisplayName("a pass is final")
	void passIsFinal() {
		when(attempts.existsByAccountRequestIdAndStatusAndMock(7, PdlIdentityVerificationStatusEnum.PASSED, false))
				.thenReturn(true);
		assertThat(challenge().getType()).isEqualTo("ALREADY_VERIFIED");
	}

	@Test
	@DisplayName("a live attempt blocks a new one; one left behind by a dead process is closed and does not")
	void inFlight() {
		PdlIdentityVerification live = new PdlIdentityVerification();
		live.setStatus(PdlIdentityVerificationStatusEnum.IN_FLIGHT);
		live.setSubmittedAt(Instant.now().minusSeconds(5));
		when(attempts.findByAccountRequestIdAndStatus(7, PdlIdentityVerificationStatusEnum.IN_FLIGHT))
				.thenReturn(List.of(live));
		assertThat(challenge().getType()).isEqualTo("IN_PROGRESS");

		live.setSubmittedAt(Instant.now().minusSeconds(600)); // far past the 45 s call timeout
		assertThat(challenge().getType()).isEqualTo("CHALLENGE");
		assertThat(live.getStatus()).isEqualTo(PdlIdentityVerificationStatusEnum.ERROR);
		assertThat(live.getErrorKind()).isEqualTo("STALE");
	}

	@Test
	@DisplayName("five chargeable attempts in 24 hours is the cap")
	void cap() {
		when(attempts.countChargeableSince(eq(7), any())).thenReturn(5L);
		assertThat(challenge().getType()).isEqualTo("ATTEMPTS_EXHAUSTED");
	}

	@Test
	@DisplayName("a challenge stores only the hash of its id, and draws distinct movements CamDigi knows")
	void issuesAChallenge() {
		var body = challenge();

		assertThat(body.getType()).isEqualTo("CHALLENGE");
		LivenessChallengeResponse c = body.getData();
		assertThat(c.challengeId()).hasSizeGreaterThan(40);
		// By our names, which the app has words for; never BLINK, which CamDigi has no code for.
		assertThat(c.actions()).hasSize(2).doesNotHaveDuplicates()
				.allMatch(a -> List.of("TURN_LEFT", "TURN_RIGHT", "NOD").contains(a));
		assertThat(c.attemptsLeft()).isEqualTo(5);

		PdlIdentityVerification row = saved.get(saved.size() - 1);
		assertThat(row.getChallengeHash()).isEqualTo(ConsentHash.sha256(c.challengeId()))
				.isNotEqualTo(c.challengeId());
		assertThat(row.getStatus()).isEqualTo(PdlIdentityVerificationStatusEnum.CHALLENGED);
		assertThat(row.getActions()).isEqualTo(String.join(",", c.actions()));
		assertThat(row.getChallengeExpiresAt()).isAfter(Instant.now().plusSeconds(590));
	}

	@Test
	@DisplayName("asking again rotates the open challenge instead of adding one")
	void rotates() {
		PdlIdentityVerification previous = new PdlIdentityVerification();
		previous.setId(60);
		previous.setStatus(PdlIdentityVerificationStatusEnum.CHALLENGED);
		previous.setChallengeHash("old");
		when(attempts.findByAccountRequestIdAndStatus(7, PdlIdentityVerificationStatusEnum.CHALLENGED))
				.thenReturn(List.of(previous));

		var c = challenge().getData();

		assertThat(saved).containsExactly(previous);
		assertThat(previous.getChallengeHash()).isEqualTo(ConsentHash.sha256(c.challengeId()));
	}

	@Test
	@DisplayName("all three movements, in an order that varies, is what the defaults ask for")
	void allThreeByDefault() throws Exception {
		Value pool = PdlIdentityVerificationService.class.getDeclaredField("actionPool").getAnnotation(Value.class);
		Value each = PdlIdentityVerificationService.class.getDeclaredField("actionsPerChallenge")
				.getAnnotation(Value.class);
		assertThat(pool.value()).isEqualTo("${pdl.liveness.actions:TURN_LEFT,TURN_RIGHT,NOD}");
		assertThat(each.value()).isEqualTo("${pdl.liveness.actions-per-challenge:3}");

		ReflectionTestUtils.setField(service, "actionPool", "TURN_LEFT,TURN_RIGHT,NOD");
		ReflectionTestUtils.setField(service, "actionsPerChallenge", 3);
		java.util.Set<List<String>> orders = new java.util.HashSet<>();
		for (int i = 0; i < 60; i++) {
			List<String> a = service.sampleActions();
			assertThat(a).containsExactlyInAnyOrder("TURN_LEFT", "TURN_RIGHT", "NOD");
			orders.add(a);
		}
		assertThat(orders).hasSizeGreaterThan(1); // six orders exist; 60 draws never give just one
	}

	// --- switched on, but not set up ----------------------------------------

	@Test
	@DisplayName("the pass marks have no default, in code or in the properties file")
	void passMarksHaveNoDefault() throws Exception {
		for (String field : List.of("passLiveness", "passFaceDocument", "passFaceMoi", "passInfo")) {
			Value v = PdlIdentityVerificationService.class.getDeclaredField(field).getAnnotation(Value.class);
			assertThat(v.value()).as(field).startsWith("${pdl.liveness.pass.").endsWith(":}");
		}
		java.util.Properties shipped = new java.util.Properties();
		try (var in = getClass().getResourceAsStream("/application.properties")) {
			shipped.load(in);
		}
		for (String key : List.of("liveness-score", "face-document-score", "face-moi-score", "info-score"))
			assertThat(shipped.getProperty("pdl.liveness.pass." + key)).as(key).isEmpty();
	}

	@Test
	@DisplayName("switched on without every pass mark, no customer is asked and CamDigi is never called")
	void noPassMarksNoCheck() throws Exception {
		open("c1");
		for (String unusable : new String[] { "", " ", "0", "1.5", "-0.2", "high" }) {
			ReflectionTestUtils.setField(service, "passFaceMoi", unusable);
			assertThat(service.notReadyBecause()).as(unusable).contains("pdl.liveness.pass");
			assertThat(challenge().getType()).as(unusable).isEqualTo("NOT_REQUIRED");
			assertThat(submit("c1").getType()).as(unusable).isEqualTo("NOT_REQUIRED");
		}
		verify(attempts, never()).save(any());
		verify(sbf, never()).verifiedInfoIdImageLiveness(any());

		ReflectionTestUtils.setField(service, "passFaceMoi", "0.85");
		assertThat(service.notReadyBecause()).isNull();
		assertThat(challenge().getType()).isEqualTo("CHALLENGE");
	}

	@Test
	@DisplayName("a pool with no movement CamDigi knows keeps the step off too")
	void noKnownMovementNoCheck() {
		for (String pool : new String[] { "", "BLINK,SMILE", " , " }) {
			ReflectionTestUtils.setField(service, "actionPool", pool);
			assertThat(service.notReadyBecause()).as(pool).contains("pdl.liveness.actions");
			assertThat(challenge().getType()).as(pool).isEqualTo("NOT_REQUIRED");
		}
	}

	@Test
	@DisplayName("the mock needs neither: it never asks CamDigi anything")
	void mockNeedsNoSetup() {
		ReflectionTestUtils.setField(service, "mock", true);
		ReflectionTestUtils.setField(service, "passLiveness", "");
		assertThat(challenge().getType()).isEqualTo("CHALLENGE");
	}

	@Test
	@DisplayName("required for approval, but not set up: nobody is approved on a check that cannot run")
	void requiredButNotSetUpBlocksApproval() {
		ReflectionTestUtils.setField(service, "requiredForApproval", true);
		ReflectionTestUtils.setField(service, "passInfo", "");
		assertThat(service.blocksApproval(req)).isTrue();
	}

	// --- submit: what each reply becomes -----------------------------------

	@Test
	@DisplayName("an unknown, expired or used challenge never reaches CamDigi")
	void deadChallenges() throws Exception {
		assertThat(submit("never-issued").getType()).isEqualTo("EXPIRED");

		PdlIdentityVerification expired = open("expired");
		expired.setChallengeExpiresAt(Instant.now().minusSeconds(1));
		assertThat(submit("expired").getType()).isEqualTo("EXPIRED");

		PdlIdentityVerification used = open("used");
		used.setStatus(PdlIdentityVerificationStatusEnum.FAILED);
		assertThat(submit("used").getType()).isEqualTo("EXPIRED");

		verify(sbf, never()).verifiedInfoIdImageLiveness(any());
	}

	@Test
	@DisplayName("an unreadable capture is refused before the claim, so it costs no attempt")
	void unreadableCapture() throws Exception {
		open("c1");
		var r = service.submit("c1", "not base64 !!!", "video/mp4", false, "x").getBody();

		assertThat(r.getType()).isEqualTo("INVALID");
		assertThat(r.getData().attemptsLeft()).isEqualTo(5);
		verify(attempts, never()).claim(any(), any(), any(), any());
		verify(sbf, never()).verifiedInfoIdImageLiveness(any());
	}

	@Test
	@DisplayName("of two submits of one challenge, the one that loses the claim does nothing")
	void lostClaim() throws Exception {
		open("c1");
		when(attempts.claim(any(), any(), any(), any())).thenReturn(0);
		assertThat(submit("c1").getType()).isEqualTo("IN_PROGRESS");
		verify(sbf, never()).verifiedInfoIdImageLiveness(any());
	}

	@Test
	@DisplayName("a blank doneBy is refused locally — never sent as \"\"")
	void blankDoneBy() throws Exception {
		open("c1");
		when(submitConfig.getDoneBy()).thenReturn(" ");
		var r = submit("c1");

		assertThat(r.getType()).isEqualTo("ERROR");
		assertThat(saved.get(saved.size() - 1).getErrorKind()).isEqualTo("NOT_CONFIGURED");
		assertThat(r.getData().attemptsLeft()).isEqualTo(5); // never left us, so not counted
		verify(sbf, never()).verifiedInfoIdImageLiveness(any());
	}

	@Test
	@DisplayName("the mock passes without calling CamDigi, and says it was the mock")
	void mock() throws Exception {
		ReflectionTestUtils.setField(service, "mock", true);
		PdlIdentityVerification row = open("c1");

		assertThat(submit("c1").getType()).isEqualTo("PASSED");
		assertThat(row.isMock()).isTrue();
		verify(sbf, never()).verifiedInfoIdImageLiveness(any());
	}

	@Test
	@DisplayName("CamDigi gets the stored NID image, the confirmed identity, doneBy KjeyPapa and its codes for the movements, in order")
	void buildsTheRequestFromWhatWasSubmitted() throws Exception {
		open("c1");
		when(sbf.verifiedInfoIdImageLiveness(any())).thenReturn(JSON.readTree(GOOD));

		submit("c1");

		ArgumentCaptor<Object> sent = ArgumentCaptor.forClass(Object.class);
		verify(sbf).verifiedInfoIdImageLiveness(sent.capture());
		CamDigiLivenessRequest body = (CamDigiLivenessRequest) sent.getValue();
		assertThat(body.doneBy()).isEqualTo("KjeyPapa");
		assertThat(body.idImage()).isEqualTo(Base64.getEncoder().encodeToString(NID_JPEG));
		assertThat(body.liveness()).isEqualTo(CAPTURE);
		// Asked of the customer as TURN_RIGHT, TURN_LEFT, NOD; sent as CamDigi's 2, 1, 3.
		assertThat(body.actions()).containsExactly("2", "1", "3");
		assertThat(body.liveness()).isEqualTo(CAPTURE); // the recording itself, untouched
		assertThat(body.userInfo().idNumber()).isEqualTo("110553867");
		assertThat(body.userInfo().dob()).isEqualTo("1990-01-03"); // stored as 03/01/1990
		assertThat(body.userInfo().issuedDate()).isEqualTo("2025-03-17");
		assertThat(body.userInfo().expiredDate()).isEqualTo("2035-03-16");
		assertThat(body.userInfo().gender()).isEqualTo("M");
		assertThat(body.userInfo().lastNameEn()).isEqualTo("SET");
		assertThat(body.userInfo().firstNameKh()).isEqualTo("មករា");
		assertThat(body.toString()).doesNotContain(CAPTURE); // never logged whole
	}

	@Test
	@DisplayName("a mirrored recording, as an iPhone makes, sends the two turns the other way round")
	void aMirroredRecordingSwapsTheTurns() throws Exception {
		open("ios");
		when(sbf.verifiedInfoIdImageLiveness(any())).thenReturn(JSON.readTree(GOOD));

		service.submit("ios", CAPTURE, "video/mp4", true, "203.0.113.9");

		ArgumentCaptor<Object> sent = ArgumentCaptor.forClass(Object.class);
		verify(sbf).verifiedInfoIdImageLiveness(sent.capture());
		// The same three movements, TURN_RIGHT, TURN_LEFT, NOD. In a mirror a
		// turn to the right looks like one to the left, and a nod like a nod.
		assertThat(((CamDigiLivenessRequest) sent.getValue()).actions()).containsExactly("1", "2", "3");
	}

	@Test
	@DisplayName("error 0 is not a pass by itself: the scores are judged, and kept")
	void judgesTheScores() throws Exception {
		open("good");
		when(sbf.verifiedInfoIdImageLiveness(any())).thenReturn(JSON.readTree(GOOD));
		assertThat(submit("good").getType()).isEqualTo("PASSED");
		PdlIdentityVerification row = saved.get(saved.size() - 1);
		assertThat(row.getStatus()).isEqualTo(PdlIdentityVerificationStatusEnum.PASSED);
		assertThat(row.getErrorKind()).isNull();
		assertThat(row.getLivenessScore()).isEqualTo(0.9248705);
		assertThat(row.getFaceDocumentScore()).isEqualTo(0.94440883);
		assertThat(row.getFaceMoiScore()).isEqualTo(0.9769943);
		assertThat(row.getInfoScore()).isEqualTo(1.0);
		assertThat(row.getIncorrectFields()).isNull();

		// The same "error 0", from someone who did not make the movements.
		// Before 2026-11-22 this was recorded as a pass.
		open("still");
		when(sbf.verifiedInfoIdImageLiveness(any()))
				.thenReturn(JSON.readTree(scores(0.21, 0.94, 0.97, 1, "[]")));
		var low = submit("still");
		assertThat(low.getType()).isEqualTo("FAILED");
		assertThat(low.getData().attemptsLeft()).isEqualTo(4);
		row = saved.get(saved.size() - 1);
		assertThat(row.getErrorKind()).isEqualTo("LIVENESS_LOW");
		assertThat(row.getLivenessScore()).isEqualTo(0.21);
		assertThat(row.getSbfError()).isZero();
	}

	@Test
	@DisplayName("an error code fails or errors by CamDX's table, and CamDigi's words go to the LPO only")
	void readsTheErrorCodes() throws Exception {
		open("b");
		when(sbf.verifiedInfoIdImageLiveness(any())).thenReturn(JSON.readTree(
				"{\"error\":500,\"message\":\"Problem with facial recognition from requested image/video\"}"));
		var failed = submit("b");
		assertThat(failed.getType()).isEqualTo("FAILED");
		assertThat(failed.getMessage()).doesNotContain("facial recognition"); // generic for the customer
		PdlIdentityVerification row = saved.get(saved.size() - 1);
		assertThat(row.getSbfMessage()).isEqualTo("Problem with facial recognition from requested image/video");
		assertThat(row.getSbfError()).isEqualTo(500);
		assertThat(row.getErrorKind()).isEqualTo("FACE_UNREADABLE");

		open("c");
		when(sbf.verifiedInfoIdImageLiveness(any())).thenReturn(JSON.readTree("{\"data\":{\"match\":true}}"));
		assertThat(submit("c").getType()).isEqualTo("ERROR");
		assertThat(saved.get(saved.size() - 1).getErrorKind()).isEqualTo("BAD_REPLY");
	}

	@Test
	@DisplayName("a call CamDigi turned away unprocessed costs the customer no attempt")
	void quotaIsNotTheCustomersAttempt() throws Exception {
		open("q");
		when(sbf.verifiedInfoIdImageLiveness(any()))
				.thenReturn(JSON.readTree("{\"error\":420,\"message\":\"Request quota reached\"}"));
		var r = submit("q");

		assertThat(r.getType()).isEqualTo("ERROR");
		assertThat(r.getData().attemptsLeft()).isEqualTo(5);
		assertThat(saved.get(saved.size() - 1).getErrorKind()).isEqualTo("QUOTA");
	}

	// --- a fault no new capture can fix ---------------------------------------

	@Test
	@DisplayName("details that do not match are referred to the LPO: no retake is offered")
	void infoMismatchIsReferred() throws Exception {
		open("m");
		when(sbf.verifiedInfoIdImageLiveness(any()))
				.thenReturn(JSON.readTree(scores(0.95, 0.94, 0.97, 0.78, "[\"dob\",\"firstNameKh\"]")));
		var r = submit("m");

		assertThat(r.getType()).isEqualTo("REFERRED");
		assertThat(r.getData().attemptsLeft()).isZero();
		assertThat(r.getMessage()).doesNotContain("dob").doesNotContain("try again");
		PdlIdentityVerification row = saved.get(saved.size() - 1);
		assertThat(row.getStatus()).isEqualTo(PdlIdentityVerificationStatusEnum.FAILED);
		assertThat(row.getErrorKind()).isEqualTo("INFO_MISMATCH");
		assertThat(row.getInfoScore()).isEqualTo(0.78);
		assertThat(row.getIncorrectFields()).isEqualTo("dob,firstNameKh"); // for the LPO
	}

	/** A judged attempt, as an earlier submit would have left it. */
	private PdlIdentityVerification judged(int id, PdlIdentityVerificationStatusEnum status, String kind,
			Instant at) {
		PdlIdentityVerification v = new PdlIdentityVerification();
		v.setId(id);
		v.setAccountRequestId(7);
		v.setStatus(status);
		v.setErrorKind(kind);
		v.setSubmittedAt(at);
		v.setCompletedAt(at);
		return v;
	}

	@Test
	@DisplayName("after such an answer no new challenge is issued, so CamDigi is not asked the same thing again")
	void noChallengeAfterAReferral() {
		Instant at = Instant.now().minusSeconds(3600);
		for (String kind : List.of("INFO_MISMATCH", "ID_NOT_FOUND", "ID_IMAGE_UNREADABLE")) {
			when(attempts.findByAccountRequestIdOrderByIdDesc(7))
					.thenReturn(List.of(judged(61, PdlIdentityVerificationStatusEnum.FAILED, kind, at)));
			var r = challenge();
			assertThat(r.getType()).as(kind).isEqualTo("REFERRED");
			assertThat(r.getData()).as(kind).isNull();
		}
		verify(attempts, never()).save(any());
	}

	@Test
	@DisplayName("a failure a retake can change does not stop the next challenge, nor does an error after it")
	void retakableFailuresDoNotRefer() {
		Instant at = Instant.now().minusSeconds(3600);
		for (String kind : List.of("LIVENESS_LOW", "FACE_DOCUMENT_LOW", "FACE_MOI_LOW", "FACE_UNREADABLE",
				"REFUSED")) {
			when(attempts.findByAccountRequestIdOrderByIdDesc(7))
					.thenReturn(List.of(judged(61, PdlIdentityVerificationStatusEnum.FAILED, kind, at)));
			assertThat(challenge().getType()).as(kind).isEqualTo("CHALLENGE");
		}
		// Newest first: an open challenge and an ERROR are not judgements, so
		// the mismatch under them still stands.
		PdlIdentityVerification open = new PdlIdentityVerification();
		open.setStatus(PdlIdentityVerificationStatusEnum.CHALLENGED);
		when(attempts.findByAccountRequestIdOrderByIdDesc(7)).thenReturn(List.of(open,
				judged(62, PdlIdentityVerificationStatusEnum.ERROR, "NO_REPLY", at.plusSeconds(60)),
				judged(61, PdlIdentityVerificationStatusEnum.FAILED, "INFO_MISMATCH", at)));
		assertThat(challenge().getType()).isEqualTo("REFERRED");
	}

	@Test
	@DisplayName("once the record is corrected, a new check may be asked for")
	void aCorrectedRecordMayBeCheckedAgain() {
		Instant at = Instant.now().minusSeconds(3600);
		when(attempts.findByAccountRequestIdOrderByIdDesc(7))
				.thenReturn(List.of(judged(61, PdlIdentityVerificationStatusEnum.FAILED, "INFO_MISMATCH", at)));

		pi.setUpdatedAt(at.minusSeconds(60)); // last changed before CamDigi judged it
		assertThat(challenge().getType()).isEqualTo("REFERRED");

		pi.setUpdatedAt(at.plusSeconds(60)); // corrected since
		assertThat(challenge().getType()).isEqualTo("CHALLENGE");
	}

	@Test
	@DisplayName("the LPO is shown the scores, the reason and the fields that did not match")
	void summaryCarriesTheScores() {
		PdlIdentityVerification v = judged(61, PdlIdentityVerificationStatusEnum.FAILED, "INFO_MISMATCH",
				Instant.now());
		v.setActions("TURN_RIGHT,TURN_LEFT,NOD");
		v.setLivenessScore(0.95);
		v.setFaceDocumentScore(0.94);
		v.setFaceMoiScore(0.97);
		v.setInfoScore(0.78);
		v.setIncorrectFields("dob,firstNameKh");
		when(attempts.findByAccountRequestIdOrderByIdDesc(7)).thenReturn(List.of(v));

		var s = service.summary(7);

		assertThat(s.state()).isEqualTo("FAILED");
		assertThat(s.errorKind()).isEqualTo("INFO_MISMATCH");
		assertThat(s.livenessScore()).isEqualTo(0.95);
		assertThat(s.faceDocumentScore()).isEqualTo(0.94);
		assertThat(s.faceMoiScore()).isEqualTo(0.97);
		assertThat(s.infoScore()).isEqualTo(0.78);
		assertThat(s.incorrectFields()).isEqualTo("dob,firstNameKh");
		assertThat(s.actions()).isEqualTo("TURN_RIGHT,TURN_LEFT,NOD");

		when(attempts.findByAccountRequestIdOrderByIdDesc(7)).thenReturn(List.of());
		assertThat(service.summary(7).livenessScore()).isNull();
		assertThat(service.summary(7).state()).isEqualTo("NOT_DONE");
	}

	@Test
	@DisplayName("every gateway failure is an ERROR; only one that never left us leaves the attempt unspent")
	void gatewayFailures() throws Exception {
		for (SbfCallException.Kind kind : SbfCallException.Kind.values()) {
			open("k-" + kind);
			// doThrow, not when(...).thenThrow: re-stubbing via when() calls the
			// previous stub, which already throws.
			doThrow(new SbfCallException(kind, null, "x")).when(sbf).verifiedInfoIdImageLiveness(any());
			var r = submit("k-" + kind);
			assertThat(r.getType()).as(kind.name()).isEqualTo("ERROR");
			assertThat(saved.get(saved.size() - 1).getErrorKind()).isEqualTo(kind.name());
			int expectedLeft = kind == SbfCallException.Kind.UNREACHABLE ? 5 : 4;
			assertThat(r.getData().attemptsLeft()).as(kind.name()).isEqualTo(expectedLeft);
		}
	}

	@Test
	@DisplayName("a long string in CamDigi's reply (an echoed image) is not kept")
	void excerptIsRedacted() throws Exception {
		open("c1");
		String image = "A".repeat(5000);
		when(sbf.verifiedInfoIdImageLiveness(any()))
				.thenReturn(JSON.readTree("{\"error\":0,\"data\":{\"photo\":\"" + image + "\",\"score\":0.93}}"));
		submit("c1");
		String kept = saved.get(saved.size() - 1).getResponseExcerpt();
		assertThat(kept).doesNotContain(image).contains("<omitted 5000 chars>").contains("0.93");
	}

	// --- the approval gate -------------------------------------------------

	@Test
	@DisplayName("approval waits for a pass only when both switches are on")
	void gate() {
		assertThat(service.blocksApproval(req)).isFalse(); // required-for-approval off
		ReflectionTestUtils.setField(service, "requiredForApproval", true);
		assertThat(service.blocksApproval(req)).isTrue();
		when(attempts.existsByAccountRequestIdAndStatusAndMock(7, PdlIdentityVerificationStatusEnum.PASSED, false))
				.thenReturn(true);
		assertThat(service.blocksApproval(req)).isFalse();
	}

	@Test
	@DisplayName("a mock pass stops counting once the mock is off")
	void mockPassExpiresWithTheMock() {
		ReflectionTestUtils.setField(service, "requiredForApproval", true);
		when(attempts.existsByAccountRequestIdAndStatusAndMock(7, PdlIdentityVerificationStatusEnum.PASSED, true))
				.thenReturn(true);
		ReflectionTestUtils.setField(service, "mock", true);
		assertThat(service.blocksApproval(req)).isFalse();
		ReflectionTestUtils.setField(service, "mock", false);
		assertThat(service.blocksApproval(req)).isTrue();
	}

	// --- helpers -----------------------------------------------------------

	@Test
	@DisplayName("only JPEG and PNG count as a usable image")
	void imageSniffing() {
		assertThat(PdlIdentityVerificationService.isJpegOrPng(NID_JPEG)).isTrue();
		assertThat(PdlIdentityVerificationService
				.isJpegOrPng(new byte[] { (byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A })).isTrue();
		assertThat(PdlIdentityVerificationService.isJpegOrPng(new byte[] { 0, 0, 0, 0x18 })).isFalse();
		assertThat(PdlIdentityVerificationService.isJpegOrPng(null)).isFalse();
	}

	@Test
	@DisplayName("base64 is decoded strictly: line breaks are fine, garbage is not")
	void strictBase64() {
		assertThat(PdlIdentityVerificationService.decode("/9j/\n4AAQ")).isNotNull();
		assertThat(PdlIdentityVerificationService.decode("not base64 !!!")).isNull();
		assertThat(PdlIdentityVerificationService.decode("")).isNull();
	}
}
