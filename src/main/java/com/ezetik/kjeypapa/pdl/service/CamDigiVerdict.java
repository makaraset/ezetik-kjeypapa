package com.ezetik.kjeypapa.pdl.service;

import java.util.ArrayList;
import java.util.List;

import com.ezetik.kjeypapa.pdl.model.PdlIdentityVerificationStatusEnum;
import com.fasterxml.jackson.databind.JsonNode;

/**
 * What one CamDigi reply comes to: the outcome, why, and the scores it carried.
 *
 * <p>The reply is read as CamDX's own document describes it ("CamDigiKey KYC
 * Verification API", release V2.1.0, section 2.4 and the error table in
 * section 3):
 *
 * <pre>
 * { "error": 0, "message": "Successfully",
 *   "data": { "userInfo": { "idNumber": "…", "score": 1, "incorrectFields": [] },
 *             "livenessScore": 0.92, "faceDocumentScore": 0.94, "faceMoiScore": 0.97 } }
 * </pre>
 *
 * <p><b>{@code error: 0} means CamDigi answered, not that the person is
 * verified.</b> The scores say how well; each runs from 0 to 1 and the caller
 * judges them. Until 2026-11-22 any reply with {@code error: 0} was recorded
 * as a pass, which would have verified a stranger who scored low.
 *
 * <p>Fails safe throughout: a reply that cannot be read, or one without all
 * four scores, is an ERROR and never a pass.
 *
 * @param status       PASSED, FAILED or ERROR
 * @param reason       why it is not a pass; null on a pass. Stored as the
 *                     attempt's {@code errorKind}, where the LPO sees it
 * @param charged      false when CamDigi refused the call before doing any
 *                     work, so it cannot have been charged and must not use up
 *                     one of the customer's attempts
 * @param retakeHelps  false when another capture would be judged the same,
 *                     because the fault is in what was submitted with it
 */
public record CamDigiVerdict(PdlIdentityVerificationStatusEnum status, String reason, boolean charged,
		boolean retakeHelps, Double livenessScore, Double faceDocumentScore, Double faceMoiScore, Double infoScore,
		String incorrectFields) {

	// --- why an attempt did not pass ------------------------------------------

	/** The identity typed in does not match the national registry's. */
	public static final String INFO_MISMATCH = "INFO_MISMATCH";
	/** The movements were not seen: not live enough. */
	public static final String LIVENESS_LOW = "LIVENESS_LOW";
	/** The face in the capture is not the one on the ID card submitted. */
	public static final String FACE_DOCUMENT_LOW = "FACE_DOCUMENT_LOW";
	/** The face in the capture is not the one the registry holds. */
	public static final String FACE_MOI_LOW = "FACE_MOI_LOW";
	/** CamDigi's 400: the ID card is not in the registry. */
	public static final String ID_NOT_FOUND = "ID_NOT_FOUND";
	/** CamDigi's 501: no face found on the ID card image. */
	public static final String ID_IMAGE_UNREADABLE = "ID_IMAGE_UNREADABLE";
	/** CamDigi's 500: no face to recognise in the capture. */
	public static final String FACE_UNREADABLE = "FACE_UNREADABLE";
	/** An error code the document does not list. */
	public static final String REFUSED = "REFUSED";
	/** CamDigi's 420: SBF's request quota is used up. */
	public static final String QUOTA = "QUOTA";
	/** CamDigi's 421: the calling address is not on their list. */
	public static final String IP_NOT_ALLOWED = "IP_NOT_ALLOWED";
	/** CamDigi's 502 to 507: a fault on their side, or the registry's. */
	public static final String CAMDIGI_ERROR = "CAMDIGI_ERROR";
	/** A reply that could not be read as the document describes one. */
	public static final String BAD_REPLY = "BAD_REPLY";

	/** Reasons a new capture cannot change: the fault is in what was submitted. */
	public static final List<String> NO_RETAKE = List.of(INFO_MISMATCH, ID_NOT_FOUND, ID_IMAGE_UNREADABLE);

	/**
	 * The least each score must reach for a pass.
	 *
	 * <p>CamDX's document gives no pass marks, and these are SBF's to set, so
	 * there is no default: see {@code pdl.liveness.pass.*}.
	 */
	public record PassMarks(double liveness, double faceDocument, double faceMoi, double info) {
	}

	public boolean passed() {
		return status == PdlIdentityVerificationStatusEnum.PASSED;
	}

	/** Judges {@code reply} against {@code marks}. */
	public static CamDigiVerdict of(JsonNode reply, PassMarks marks) {
		JsonNode err = reply == null ? null : reply.get("error");
		if (err == null || !err.isNumber())
			return error(BAD_REPLY, true);
		int code = err.asInt();
		if (code != 0)
			return refused(code);

		JsonNode data = reply.path("data");
		JsonNode info = data.path("userInfo");
		Double liveness = score(data.path("livenessScore"));
		Double faceDocument = score(data.path("faceDocumentScore"));
		Double faceMoi = score(data.path("faceMoiScore"));
		Double infoScore = score(info.path("score"));
		String incorrect = fields(info.path("incorrectFields"));

		PdlIdentityVerificationStatusEnum status;
		String reason;
		if (liveness == null || faceDocument == null || faceMoi == null || infoScore == null) {
			// Answered, but not in the shape the document gives. Never a pass.
			status = PdlIdentityVerificationStatusEnum.ERROR;
			reason = BAD_REPLY;
		} else if (infoScore < marks.info()) {
			// First, because it is the one a new capture cannot change.
			status = PdlIdentityVerificationStatusEnum.FAILED;
			reason = INFO_MISMATCH;
		} else if (liveness < marks.liveness()) {
			status = PdlIdentityVerificationStatusEnum.FAILED;
			reason = LIVENESS_LOW;
		} else if (faceDocument < marks.faceDocument()) {
			status = PdlIdentityVerificationStatusEnum.FAILED;
			reason = FACE_DOCUMENT_LOW;
		} else if (faceMoi < marks.faceMoi()) {
			status = PdlIdentityVerificationStatusEnum.FAILED;
			reason = FACE_MOI_LOW;
		} else {
			status = PdlIdentityVerificationStatusEnum.PASSED;
			reason = null;
		}
		return new CamDigiVerdict(status, reason, true, reason == null || !NO_RETAKE.contains(reason), liveness,
				faceDocument, faceMoi, infoScore, incorrect);
	}

	/** A reply whose {@code error} is not 0, by the document's error table. */
	private static CamDigiVerdict refused(int code) {
		return switch (code) {
		case 400 -> failed(ID_NOT_FOUND);
		case 501 -> failed(ID_IMAGE_UNREADABLE);
		case 500 -> failed(FACE_UNREADABLE);
		case 420 -> error(QUOTA, false);
		case 421 -> error(IP_NOT_ALLOWED, false);
		case 502, 503, 504, 505, 506, 507 -> error(CAMDIGI_ERROR, true);
		// Not in the document. As before: an answer that is not a yes is a no.
		default -> failed(REFUSED);
		};
	}

	private static CamDigiVerdict failed(String reason) {
		return new CamDigiVerdict(PdlIdentityVerificationStatusEnum.FAILED, reason, true,
				!NO_RETAKE.contains(reason), null, null, null, null, null);
	}

	private static CamDigiVerdict error(String reason, boolean charged) {
		return new CamDigiVerdict(PdlIdentityVerificationStatusEnum.ERROR, reason, charged, true, null, null, null,
				null, null);
	}

	/** A score from 0 to 1, or null: a missing, non-numeric or out-of-range one is no score. */
	private static Double score(JsonNode n) {
		if (n == null || !n.isNumber())
			return null;
		double v = n.asDouble();
		return v >= 0 && v <= 1 ? v : null;
	}

	/** The field names CamDigi says do not match, comma-separated; null when none. */
	private static String fields(JsonNode n) {
		if (n == null || !n.isArray() || n.isEmpty())
			return null;
		List<String> names = new ArrayList<>();
		for (JsonNode f : n) {
			String s = f.asText("").trim();
			// A name, not a value: nothing a customer typed is copied from here.
			if (s.matches("[A-Za-z]{1,30}"))
				names.add(s);
		}
		String joined = String.join(",", names);
		return joined.isEmpty() ? null : joined.length() <= 255 ? joined : joined.substring(0, 255);
	}
}
