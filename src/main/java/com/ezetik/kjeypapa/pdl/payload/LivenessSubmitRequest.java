package com.ezetik.kjeypapa.pdl.payload;

/**
 * The customer's liveness capture, base64, answering one challenge.
 *
 * @param mirrored true when the recording shows the customer as a mirror
 *                 would, false or absent when it shows them as another person
 *                 sees them. A turn to the left looks opposite in the two, so
 *                 CamDigi's left and right codes are chosen by it.
 */
public record LivenessSubmitRequest(String challengeId, String liveness, String mimeType, Boolean mirrored) {

	@Override
	public String toString() {
		return "LivenessSubmitRequest[challengeId=<redacted>, liveness="
				+ (liveness == null ? 0 : liveness.length()) + " chars, mimeType=" + mimeType + ", mirrored="
				+ mirrored + "]";
	}
}
