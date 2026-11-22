package com.ezetik.kjeypapa.pdl.payload;

import java.time.Instant;

/**
 * The CamDigi verification of one account request, as the LPO sees it.
 *
 * @param enabled  whether verification runs at all ({@code pdl.liveness.enabled})
 * @param required whether approval waits for a pass ({@code pdl.liveness.required-for-approval})
 * @param state    PASSED, or else the latest attempt's status, or NOT_DONE
 * @param attempts how many were submitted, ever
 * @param errorKind why the attempt shown was not a pass, for example
 *                  {@code INFO_MISMATCH} or {@code LIVENESS_LOW}
 * @param mock     the pass came from the mock, not CamDigi
 * @param livenessScore     CamDigi's scores for the attempt shown, each from 0
 *                          to 1; null when its reply carried none
 * @param faceDocumentScore the capture's face against the ID card image
 * @param faceMoiScore      the capture's face against the national registry's
 * @param infoScore         the details typed in against the registry's
 * @param incorrectFields   the fields CamDigi says do not match, comma-separated
 */
public record IdentityVerificationSummary(boolean enabled, boolean required, String state, int attempts,
		Instant lastAttemptAt, String actions, Integer sbfError, String sbfMessage, String errorKind,
		boolean mock, Double livenessScore, Double faceDocumentScore, Double faceMoiScore, Double infoScore,
		String incorrectFields) {
}
