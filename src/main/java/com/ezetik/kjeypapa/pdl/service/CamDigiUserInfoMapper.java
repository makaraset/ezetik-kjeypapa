package com.ezetik.kjeypapa.pdl.service;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

import com.ezetik.kjeypapa.pdl.model.PdlPersonalInfo;
import com.ezetik.kjeypapa.pdl.payload.camdigi.VerifiedInfo;

/**
 * CamDigi's {@code userInfo}, built from the identity the customer confirmed.
 *
 * <p>This is the <b>only</b> place CamDigi's date and gender formats live.
 * SBF's swagger types every field as a bare string. The formats are from
 * CamDX's own document ("CamDigiKey KYC Verification API", release V2.1.0):
 * dates as {@code yyyy-MM-dd} and gender as {@code M} or {@code F}. Whether
 * SBF's gateway passes them through as they are is not yet seen; if the first
 * real check says otherwise, change them here and nowhere else.
 */
public final class CamDigiUserInfoMapper {

	private CamDigiUserInfoMapper() {
	}

	/** CamDigi's date format. We store dd/MM/yyyy, which it would not match. */
	static final DateTimeFormatter DATE_OUT = DateTimeFormatter.ofPattern("yyyy-MM-dd");

	/** CamDigi takes M or F, which is how we store it. */
	static String gender(String stored) {
		return trim(stored);
	}

	public static VerifiedInfo from(PdlPersonalInfo p) {
		return new VerifiedInfo(date(p.getDateOfBirth()), date(p.getIdExpiryDate()), trim(p.getLatinFirstName()),
				trim(p.getKhmerFirstName()), gender(p.getGender()), trim(p.getIdNo()), date(p.getIdIssuedDate()),
				trim(p.getLatinFamilyName()), trim(p.getKhmerFamilyName()));
	}

	/**
	 * The identity fields this row lacks for a CamDigi check; empty means it
	 * is complete. Issue and expiry dates are optional on our side, so they
	 * are sent blank rather than refused.
	 */
	public static List<String> missing(PdlPersonalInfo p) {
		List<String> m = new ArrayList<>();
		if (p == null) {
			m.add("personal information");
			return m;
		}
		if (trim(p.getIdNo()).isEmpty())
			m.add("ID number");
		if (trim(p.getDateOfBirth()).isEmpty())
			m.add("date of birth");
		if (trim(p.getGender()).isEmpty())
			m.add("gender");
		if (trim(p.getLatinFamilyName()).isEmpty() || trim(p.getLatinFirstName()).isEmpty())
			m.add("Latin name");
		if (trim(p.getKhmerFamilyName()).isEmpty() || trim(p.getKhmerFirstName()).isEmpty())
			m.add("Khmer name");
		return m;
	}

	/** Re-formats a stored date; one that does not parse is sent as stored. */
	static String date(String stored) {
		String t = trim(stored);
		if (t.isEmpty())
			return "";
		LocalDate d = PersonalInfoValidator.parse(t);
		return d == null ? t : d.format(DATE_OUT);
	}

	private static String trim(String s) {
		return s == null ? "" : s.trim();
	}
}
