package com.ezetik.kjeypapa.pdl.payload.camdigi;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * The movements CamDigi's liveness check knows, and the code it takes for each.
 *
 * <p>From CamDX's own document, "CamDigiKey KYC Verification API", release
 * V2.1.0, section 2.4: {@code actions} is a list of these codes, in the order
 * the customer made the movements, for example {@code ["2","1","3"]}.
 *
 * <p>Two vocabularies, on purpose. The names here go to the app, which has
 * words for them in English and Khmer; the codes go to CamDigi. Nothing else
 * may be asked of a customer: a movement CamDigi has no code for cannot be
 * checked.
 *
 * <p><b>Left and right depend on the recording.</b> The app asks for the
 * customer's own left and right. A phone's front camera may record them as a
 * mirror shows them or as another person sees them, and the same turn looks
 * opposite in the two: the camera library the app uses mirrors the recording
 * on iPhone and does not on Android. So the app says which it sent, and
 * {@link #codes} gives CamDigi the code for what the recording shows.
 *
 * <p><b>Not settled:</b> the document does not say which of the two CamDigi
 * reads "left" from. {@link #CODES_DESCRIBE_UNMIRRORED} takes it to be a
 * recording that is not mirrored, which is what a phone's own camera app
 * records. If the first real check shows the opposite, change that constant
 * and nothing else.
 */
public enum CamDigiAction {

	/** "turn face to the left" */
	TURN_LEFT("1"),
	/** "turn face to the right" */
	TURN_RIGHT("2"),
	/** "nod the head" */
	NOD("3");

	private final String code;

	CamDigiAction(String code) {
		this.code = code;
	}

	/** What CamDigi's {@code actions} list carries for this movement. */
	public String code() {
		return code;
	}

	/** The movement with this name, whatever its case; empty for any other. */
	public static Optional<CamDigiAction> named(String name) {
		if (name == null)
			return Optional.empty();
		String n = name.trim().toUpperCase(Locale.ROOT);
		for (CamDigiAction a : values())
			if (a.name().equals(n))
				return Optional.of(a);
		return Optional.empty();
	}

	/**
	 * True when CamDigi's "left" is the customer's own left as a recording
	 * that is not mirrored shows it. An assumption until one real check has
	 * been seen; see the class comment.
	 */
	public static final boolean CODES_DESCRIBE_UNMIRRORED = true;

	/**
	 * CamDigi's codes for these names, in the same order, for a recording that
	 * is or is not mirrored. In the kind of recording CamDigi does not read
	 * "left" from, a turn to the customer's left looks like one to the right,
	 * so the two turns change codes; a nod looks the same either way.
	 *
	 * <p>A name that is not a movement is left out, so a code is never
	 * invented for it.
	 */
	public static List<String> codes(List<String> names, boolean mirroredRecording) {
		boolean swapTurns = mirroredRecording == CODES_DESCRIBE_UNMIRRORED;
		List<String> out = new ArrayList<>();
		if (names != null)
			for (String n : names)
				named(n).ifPresent(a -> out.add(swapTurns ? a.otherWay().code() : a.code()));
		return List.copyOf(out);
	}

	/** The same turn seen from the other side; a nod is itself. */
	private CamDigiAction otherWay() {
		return switch (this) {
		case TURN_LEFT -> TURN_RIGHT;
		case TURN_RIGHT -> TURN_LEFT;
		case NOD -> NOD;
		};
	}
}
