package com.ezetik.kjeypapa.pdl.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.ezetik.kjeypapa.pdl.model.PdlIdentityVerificationStatusEnum;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * How one CamDigi reply is judged.
 *
 * <p>The replies are in the shape CamDX's own document gives ("CamDigiKey KYC
 * Verification API", release V2.1.0, section 2.4, and the error table in
 * section 3). Until 2026-11-22 any reply with {@code error: 0} was recorded
 * as a pass; {@code error: 0} only means CamDigi answered.
 */
class CamDigiVerdictTest {

	private static final ObjectMapper JSON = new ObjectMapper();

	/** Deliberately all different, so a mark applied to the wrong score shows. */
	private static final CamDigiVerdict.PassMarks MARKS = new CamDigiVerdict.PassMarks(0.90, 0.80, 0.70, 1.0);

	private static CamDigiVerdict judge(String reply) throws Exception {
		return CamDigiVerdict.of(JSON.readTree(reply), MARKS);
	}

	private static String reply(double liveness, double faceDocument, double faceMoi, double info) {
		return "{\"error\":0,\"message\":\"Successfully\",\"data\":{\"userInfo\":{\"idNumber\":\"010682723\","
				+ "\"score\":" + info + ",\"incorrectFields\":[]},\"livenessScore\":" + liveness
				+ ",\"faceDocumentScore\":" + faceDocument + ",\"faceMoiScore\":" + faceMoi + "}}";
	}

	@Test
	@DisplayName("CamDX's own example of a good answer passes, and its scores are kept")
	void theDocumentsExample() throws Exception {
		CamDigiVerdict v = judge("{\"error\":0,\"message\":\"Successfully\",\"data\":{\"userInfo\":"
				+ "{\"idNumber\":\"010682723\",\"score\":1,\"incorrectFields\":[]},\"livenessScore\":0.9248705,"
				+ "\"faceDocumentScore\":0.94440883,\"faceMoiScore\":0.9769943}}");

		assertThat(v.passed()).isTrue();
		assertThat(v.reason()).isNull();
		assertThat(v.charged()).isTrue();
		assertThat(v.livenessScore()).isEqualTo(0.9248705);
		assertThat(v.faceDocumentScore()).isEqualTo(0.94440883);
		assertThat(v.faceMoiScore()).isEqualTo(0.9769943);
		assertThat(v.infoScore()).isEqualTo(1.0);
		assertThat(v.incorrectFields()).isNull();
	}

	@Test
	@DisplayName("a score exactly at its mark passes; one a hair under does not")
	void atTheMark() throws Exception {
		assertThat(judge(reply(0.90, 0.80, 0.70, 1.0)).passed()).isTrue();
		assertThat(judge(reply(0.8999, 0.80, 0.70, 1.0)).reason()).isEqualTo("LIVENESS_LOW");
		assertThat(judge(reply(0.90, 0.7999, 0.70, 1.0)).reason()).isEqualTo("FACE_DOCUMENT_LOW");
		assertThat(judge(reply(0.90, 0.80, 0.6999, 1.0)).reason()).isEqualTo("FACE_MOI_LOW");
		assertThat(judge(reply(0.90, 0.80, 0.70, 0.9999)).reason()).isEqualTo("INFO_MISMATCH");
	}

	@Test
	@DisplayName("each mark is applied to its own score")
	void eachMarkToItsOwnScore() throws Exception {
		// 0.75 is under the face-document mark (0.80) and over the face-MOI one (0.70).
		assertThat(judge(reply(0.95, 0.75, 0.75, 1.0)).reason()).isEqualTo("FACE_DOCUMENT_LOW");
		assertThat(judge(reply(0.95, 0.85, 0.75, 1.0)).passed()).isTrue();
		// 0.85 is over both face marks and under the liveness one (0.90).
		assertThat(judge(reply(0.85, 0.85, 0.85, 1.0)).reason()).isEqualTo("LIVENESS_LOW");
	}

	@Test
	@DisplayName("a low score fails although error is 0: a still photo is not a pass")
	void errorZeroIsNotAPass() throws Exception {
		CamDigiVerdict v = judge(reply(0.12, 0.95, 0.97, 1.0));

		assertThat(v.status()).isEqualTo(PdlIdentityVerificationStatusEnum.FAILED);
		assertThat(v.reason()).isEqualTo("LIVENESS_LOW");
		assertThat(v.retakeHelps()).isTrue();
		assertThat(v.livenessScore()).isEqualTo(0.12); // kept for the LPO all the same
	}

	@Test
	@DisplayName("details that do not match come first, and no retake can change them")
	void infoMismatchFirst() throws Exception {
		// Everything is low here; the reason given is the one that settles what happens next.
		CamDigiVerdict v = judge("{\"error\":0,\"data\":{\"userInfo\":{\"score\":0.67,\"incorrectFields\":"
				+ "[\"dob\",\"firstNameKh\",\"lastNameKh\"]},\"livenessScore\":0.2,\"faceDocumentScore\":0.3,"
				+ "\"faceMoiScore\":0.1}}");

		assertThat(v.status()).isEqualTo(PdlIdentityVerificationStatusEnum.FAILED);
		assertThat(v.reason()).isEqualTo("INFO_MISMATCH");
		assertThat(v.retakeHelps()).isFalse();
		assertThat(v.incorrectFields()).isEqualTo("dob,firstNameKh,lastNameKh");
	}

	@Test
	@DisplayName("only field names are kept from incorrectFields, never a value")
	void incorrectFieldsAreNamesOnly() throws Exception {
		CamDigiVerdict v = judge("{\"error\":0,\"data\":{\"userInfo\":{\"score\":0.5,\"incorrectFields\":"
				+ "[\"dob\",\"SET MAKARA 1990-01-03\",\"\",42,\"gender\"]},\"livenessScore\":0.95,"
				+ "\"faceDocumentScore\":0.95,\"faceMoiScore\":0.95}}");

		assertThat(v.incorrectFields()).isEqualTo("dob,gender");
	}

	@Test
	@DisplayName("a reply without every score is unreadable, never a pass")
	void missingScores() throws Exception {
		for (String reply : new String[] {
				"{\"error\":0}",
				"{\"error\":0,\"message\":\"Successfully\",\"data\":{}}",
				"{\"error\":0,\"data\":{\"match\":true}}",
				// one of the four missing, in turn
				"{\"error\":0,\"data\":{\"userInfo\":{\"score\":1},\"faceDocumentScore\":0.95,\"faceMoiScore\":0.95}}",
				"{\"error\":0,\"data\":{\"userInfo\":{\"score\":1},\"livenessScore\":0.95,\"faceMoiScore\":0.95}}",
				"{\"error\":0,\"data\":{\"userInfo\":{\"score\":1},\"livenessScore\":0.95,\"faceDocumentScore\":0.95}}",
				"{\"error\":0,\"data\":{\"livenessScore\":0.95,\"faceDocumentScore\":0.95,\"faceMoiScore\":0.95}}",
				// a score that is not a number from 0 to 1
				"{\"error\":0,\"data\":{\"userInfo\":{\"score\":1},\"livenessScore\":\"0.95\","
						+ "\"faceDocumentScore\":0.95,\"faceMoiScore\":0.95}}",
				"{\"error\":0,\"data\":{\"userInfo\":{\"score\":1},\"livenessScore\":95,"
						+ "\"faceDocumentScore\":0.95,\"faceMoiScore\":0.95}}",
				"{\"error\":0,\"data\":{\"userInfo\":{\"score\":1},\"livenessScore\":-0.1,"
						+ "\"faceDocumentScore\":0.95,\"faceMoiScore\":0.95}}" }) {
			CamDigiVerdict v = judge(reply);
			assertThat(v.status()).as(reply).isEqualTo(PdlIdentityVerificationStatusEnum.ERROR);
			assertThat(v.reason()).as(reply).isEqualTo("BAD_REPLY");
		}
	}

	@Test
	@DisplayName("a reply with no numeric error is unreadable too")
	void noErrorField() throws Exception {
		for (String reply : new String[] { "{}", "{\"data\":{\"livenessScore\":0.99}}", "{\"error\":\"0\"}",
				"{\"error\":null}" })
			assertThat(judge(reply).reason()).as(reply).isEqualTo("BAD_REPLY");
		assertThat(CamDigiVerdict.of((JsonNode) null, MARKS).reason()).isEqualTo("BAD_REPLY");
	}

	@Test
	@DisplayName("the error table: what each code becomes")
	void theErrorTable() throws Exception {
		record Row(int code, PdlIdentityVerificationStatusEnum status, String reason, boolean charged,
				boolean retakeHelps) {
		}
		var failed = PdlIdentityVerificationStatusEnum.FAILED;
		var error = PdlIdentityVerificationStatusEnum.ERROR;
		for (Row r : new Row[] {
				// the fault is in what was submitted: a new capture cannot change it
				new Row(400, failed, "ID_NOT_FOUND", true, false),
				new Row(501, failed, "ID_IMAGE_UNREADABLE", true, false),
				// no face to recognise in the capture: a new one can
				new Row(500, failed, "FACE_UNREADABLE", true, true),
				// turned away before any work was done: not charged
				new Row(420, error, "QUOTA", false, true),
				new Row(421, error, "IP_NOT_ALLOWED", false, true),
				// their side, or the registry's
				new Row(502, error, "CAMDIGI_ERROR", true, true),
				new Row(503, error, "CAMDIGI_ERROR", true, true),
				new Row(504, error, "CAMDIGI_ERROR", true, true),
				new Row(505, error, "CAMDIGI_ERROR", true, true),
				new Row(506, error, "CAMDIGI_ERROR", true, true),
				new Row(507, error, "CAMDIGI_ERROR", true, true),
				// not in the document: an answer that is not a yes is a no
				new Row(7, failed, "REFUSED", true, true),
				new Row(-1, failed, "REFUSED", true, true) }) {
			CamDigiVerdict v = judge("{\"error\":" + r.code() + ",\"message\":\"whatever they say\"}");
			assertThat(v.status()).as("%d", r.code()).isEqualTo(r.status());
			assertThat(v.reason()).as("%d", r.code()).isEqualTo(r.reason());
			assertThat(v.charged()).as("%d charged", r.code()).isEqualTo(r.charged());
			assertThat(v.retakeHelps()).as("%d retake", r.code()).isEqualTo(r.retakeHelps());
			assertThat(v.passed()).isFalse();
		}
	}

	@Test
	@DisplayName("scores sent with an error code are not a pass")
	void scoresWithAnErrorCode() throws Exception {
		CamDigiVerdict v = judge("{\"error\":500,\"data\":{\"userInfo\":{\"score\":1},\"livenessScore\":0.99,"
				+ "\"faceDocumentScore\":0.99,\"faceMoiScore\":0.99}}");

		assertThat(v.passed()).isFalse();
		assertThat(v.reason()).isEqualTo("FACE_UNREADABLE");
	}

	@Test
	@DisplayName("every reason fits the column it is stored in")
	void reasonsFitTheColumn() {
		for (String reason : new String[] { CamDigiVerdict.INFO_MISMATCH, CamDigiVerdict.LIVENESS_LOW,
				CamDigiVerdict.FACE_DOCUMENT_LOW, CamDigiVerdict.FACE_MOI_LOW, CamDigiVerdict.ID_NOT_FOUND,
				CamDigiVerdict.ID_IMAGE_UNREADABLE, CamDigiVerdict.FACE_UNREADABLE, CamDigiVerdict.REFUSED,
				CamDigiVerdict.QUOTA, CamDigiVerdict.IP_NOT_ALLOWED, CamDigiVerdict.CAMDIGI_ERROR,
				CamDigiVerdict.BAD_REPLY })
			assertThat(reason).hasSizeLessThanOrEqualTo(30); // pdl_identity_verification.error_kind
	}
}
