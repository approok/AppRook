package com.approok.test.pdf;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;

import org.apache.commons.lang3.tuple.Pair;

import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;

/**
 * Extracts fields and line items from the detailed tax declaration template. Prepare the
 * document with {@link #init()} before parsing.
 */
public class TaxDecPro extends AbstractPdfParser {

	/**
	 * Opens the sample document and prepares extraction settings.
	 *
	 * @param file local PDF matching the detailed declaration template
	 */
	public TaxDecPro(File file) {
		super(file);
	}

	@Override
	public void parse(Handler<AsyncResult<JsonObject>> handler) {
		try {
			JsonObject taxDec = new JsonObject();
			String year = searchTerm("Yıl", 0, 1, 1).get(0);
			taxDec.put("year", year);

			String taxNum = searchTerm("Vergi Kimlik Numarası", 0, 1, 1).get(0);
			taxDec.put("taxNum", taxNum);

			String email = searchTerm("E-Posta Adresi", 0, 1, 1).get(0);
			taxDec.put("email", email);

			String tradeRegisterNum = searchTerm("Ticaret Sicil No", 0, 1, 1).get(0);
			taxDec.put("tradeRegisterNum", tradeRegisterNum);

			String title = searchTerm("Soyadı (Unvanı)", 0, -1, 1).get(0);
			title += " " + searchTerm("Adı (Unvanın Devamı)", 0, -1, 1).get(0);
			taxDec.put("title", title);

			String tradeBalanceProfit = searchTerm("Ticari Bilanço Karı", 0, -1, 1).get(0);
			taxDec.put("tradeBalanceProfit", tradeBalanceProfit);

			String tradeBalanceLoss = searchTerm("Ticari Bilanço Zararı", 0, -1, 1).get(0);
			taxDec.put("tradeBalanceLoss", tradeBalanceLoss);

			int taxDecLineStart = getLineNumber("VERGİ BİLDİRİMİ", 1);

			int taxDecLineEnd = getLineNumber("MAHSUP EDİLECEK VERGİLER", 1);

			if (taxDecLineStart != -1) {
				JsonObject taxNotices = new JsonObject();
				for (int i = taxDecLineStart + 1; i < taxDecLineEnd; i++) {
					Pair<String, String> term = getFirstTermNumericVal(i);
					if (term != null) {
						taxNotices.put(term.getKey().trim(), Double.valueOf(term.getValue()));
					}
				}
				taxDec.put("taxNotices", taxNotices);

			}

			int taxesToBeDeductedLineStart = getLineNumber("MAHSUP EDİLECEK VERGİLER", 1);
			int taxesToBeDeductedLineEnd = getLineNumber("Bilanço Tipi", 1);

			if (taxesToBeDeductedLineStart != -1) {
				JsonObject taxesToBeDeducted = new JsonObject();
				for (int i = taxesToBeDeductedLineStart + 1; i < taxesToBeDeductedLineEnd; i++) {
					Pair<String, String> term = getFirstTermNumericVal(i);
					if (term != null) {
						taxesToBeDeducted.put(term.getKey().trim(), Double.valueOf(term.getValue()));
					}
				}

				taxDec.put("taxesToBeDeducted", taxesToBeDeducted);
			}

			int additionalInfoLineStart = getLineNumber("EK BİLGİLER", 1);
			int additionalInfoLineEnd = getLineNumber("TEK DÜZEN HESAP PLANI AYRINTILI BİLANÇO VE AYRINTILI GELİR TABLOSU", 1);

			if (additionalInfoLineStart != -1) {
				JsonObject additionalInfo = new JsonObject();
				for (int i = additionalInfoLineStart + 1; i < additionalInfoLineEnd; i++) {

					Pair<String, String> term = getFirstTermNumericVal(i);
					if (term != null) {
						additionalInfo.put(term.getKey().trim(), Double.valueOf(term.getValue()));
					}
				}
				taxDec.put("additionalInfo", additionalInfo);
			}

			int activeTableStart = getLineNumber("TEK DÜZEN HESAP PLANI AYRINTILI BİLANÇO VE AYRINTILI GELİR TABLOSU", 1);
			int activeTableEnd = getLineNumber("AKTİF TOPLAMI", 1) + 1;

			int pasiveTableStart = getLineNumber("PASİF", 1, true) + 1;
			int pasiveTableEnd = getLineNumber("PASİF TOPLAMI", 1) + 1;

			int incomeTableStart = getLineNumber("GELİR TABLOSU", 1, true) + 1;
			int incomeTableEnd = getLineNumber("Dönem Net Karı veya Zararı", 1) + 1;

			taxDec.put("statementActive", getStatement(activeTableStart, activeTableEnd));

			int activeFootNoteLineStart = getLineNumber("DİPNOT", activeTableEnd, pasiveTableStart, 1, true);

			if (activeFootNoteLineStart != -1) {
				StringBuilder activeFootNote = new StringBuilder();
				for (int i = activeFootNoteLineStart + 1; i < pasiveTableStart; i++) {
					activeFootNote.append(getRawData()[i]);
					activeFootNote.append(System.lineSeparator());
				}
				taxDec.put("activeFootNote", activeFootNote);
			}

			taxDec.put("statementPasive", getStatement(pasiveTableStart, pasiveTableEnd));

			int pasiveFootNoteLineStart = getLineNumber("DİPNOT", pasiveTableEnd, incomeTableStart, 1, true);

			if (pasiveFootNoteLineStart != -1) {
				StringBuilder pasiveFootNote = new StringBuilder();
				for (int i = pasiveFootNoteLineStart + 1; i < incomeTableStart - 1; i++) {
					pasiveFootNote.append(getRawData()[i]);
					pasiveFootNote.append(System.lineSeparator());
				}
				taxDec.put("activeFootNote", pasiveFootNote);
			}

			taxDec.put("incomeStatement", getStatement(incomeTableStart, incomeTableEnd));

			int incomeFootNoteLineStart = getLineNumber("DİPNOT", incomeTableEnd, getRawData().length, 1, true);

			if (incomeFootNoteLineStart != -1) {
				StringBuilder incomeFootNote = new StringBuilder();
				for (int i = incomeFootNoteLineStart + 1; i < getRawData().length - 1; i++) {
					if (getRawData()[i].toUpperCase().equals(getRawData()[i]) && !getRawData()[i].toUpperCase().equals("DİPNOT")) {
						break;
					}
					incomeFootNote.append(getRawData()[i]);
					incomeFootNote.append(System.lineSeparator());

				}
				taxDec.put("incomeFootNote", incomeFootNote.toString());
			}

			String transferPricingRelatedPersonsString = "TRANSFER FİYATLANDIRMASI KAPSAMINDAKİ İLİŞKİLİ KİŞİLERE İLİŞKİN BİLGİLER";

			int transferPricingRelatedPersonsLineStart = getLineNumber(transferPricingRelatedPersonsString, 0, getRawData().length - 1, 1, false);
			JsonArray transferPricingRelatedPersons = new JsonArray();
			while (transferPricingRelatedPersonsLineStart != -1) {
				JsonObject result = readTextColumnBasedTable(transferPricingRelatedPersonsLineStart + 1, -1, 2, 12, null);
				transferPricingRelatedPersons.addAll(result.getJsonArray("items").asList());
				transferPricingRelatedPersonsLineStart = getLineNumber(transferPricingRelatedPersonsString, result.getInteger("endLine") - 1, getRawData().length - 1, 1, false);
			}

			taxDec.put("transferPricingRelatedPersons", transferPricingRelatedPersons);

			String transferPricingTrxRelatedPersonsString = "İLİŞKTİLRİ AKNİŞSİLFERL FEİ YGAETRLÇAENKDLIREMŞTAİSRIİ LKEANP STARMANINSDFAEKRİ FİLİİYŞAKTİLİA KNİDŞİILREMRAES İILNİAŞ KİLİNİŞ BKİLNG İŞİLLEERMLER";

			int transferPricingTrxRelatedPersonsLineStart = getLineNumber(transferPricingTrxRelatedPersonsString, 0, getRawData().length - 1, 1, false);

			JsonArray transferPricingTrxRelatedPersons = new JsonArray();
			while (transferPricingTrxRelatedPersonsLineStart != -1) {
				List<String> headers = new ArrayList<>();
				headers.add("Hesap Adı");
				headers.add("Alım");
				headers.add("Satım");
				headers.add("Açıklama");
				JsonObject result = readTextColumnBasedTable(transferPricingTrxRelatedPersonsLineStart + 2, -1, 1, 18, headers);
				transferPricingTrxRelatedPersons.addAll(result.getJsonArray("items").asList());
				transferPricingTrxRelatedPersonsLineStart = getLineNumber(transferPricingTrxRelatedPersonsString, result.getInteger("endLine") - 1, getRawData().length - 1, 1,
						false);

			}

			taxDec.put("transferPricingTrxRelatedPersons", transferPricingTrxRelatedPersons);

			String corporatePartnersString = "KURUM ORTAKLARINA VE YÖNETİM KURULU ÜYELERİNE İLİŞKİN LİSTE";

			int corporatePartnersLineStart = getLineNumber(corporatePartnersString, 0, getRawData().length - 1, 1, false);
			int corporatePartnersLineEnd = getLineNumber(transferPricingRelatedPersonsString, 0, getRawData().length - 1, 1, false);
			JsonArray corporatePartners = new JsonArray();
			while (corporatePartnersLineStart != -1) {
				List<String> headers = new ArrayList<>();
				headers.add("Genel Md./ Müdür Y.");
				headers.add("Y. Kurulu Üyesi");
				headers.add("Ortak");
				headers.add("Kanuni Temsilci");
				headers.add("VKN");
				headers.add("Soyadı/Ünvanı");
				headers.add("Adı/Ünvanın Devamı");
				headers.add("İkametgah Adresi");
				headers.add("TC No");
				headers.add("İrtibat Tel");
				headers.add("Hisse Oranı");
				JsonObject result = readTextColumnBasedTable(corporatePartnersLineStart + 5, corporatePartnersLineEnd, 3, 12, headers);
				corporatePartners.addAll(result.getJsonArray("items").asList());
				corporatePartnersLineStart = getLineNumber(corporatePartnersString, result.getInteger("endLine") - 1, corporatePartnersLineEnd, 1, false);

			}

			taxDec.put("corporatePartners", corporatePartners);

			handler.handle(Future.succeededFuture(taxDec));

		} catch (Exception e) {
			e.printStackTrace();
			handler.handle(Future.failedFuture(e));
		}

	}

	private JsonObject getStatement(int activeTableStart, int activeTableEnd) throws Exception {
		Map<String, List<JsonObject>> incomeStatements = null;
		String[] periods = null;
		int periodLineNum = -1;
		String group1 = "";
		String group2 = "";
		for (int i = activeTableStart + 1; i < activeTableEnd; i++) {

			if (getRawData()[i].startsWith("(")) {
				periods = getRawData()[i].replace("(", "").replace(")", "").split(" ");
				periodLineNum = i;
			}

			if (periods == null || i == periodLineNum) {
				continue;
			}

			if (incomeStatements == null) {
				incomeStatements = new HashMap<>();
				for (String period : periods) {
					incomeStatements.put(period, new ArrayList<>());
				}
			}

			int level = getRawData()[i].startsWith(".  ") ? 3 : (getRawData()[i].startsWith(". ") ? 2 : 1);

			JsonObject row = null;
			int periodNum = 1;
			for (String period : periods) {
				Pair<String, String> term = getTermNumericVal(i, periodNum, level == 3 ? ".   " : ". ");
				if (term != null) {
					String newGroup1 = level == 1 ? getRawData()[i].substring(0, 2).replace(" ", "").replace(".", "") : group1;

					if (!newGroup1.equals(group1)) {
						group2 = "";
					}
					group1 = newGroup1;
					group2 = level == 2 ? getRawData()[i].substring(0, 3).replace(" ", "").replace(".", "") : group2;

					String desc = term.getKey();
					desc = desc.trim();
					row = new JsonObject();
					String groupDesc = group1 + (group2.isEmpty() ? "" : "-" + group2);

					if (!desc.contains(".")) {
						groupDesc = "";
						for (String word : desc.split(" ")) {
							groupDesc += word.substring(0, 1).toUpperCase();
						}
					}

					row.put("group", groupDesc);
					row.put("level", level);

					desc = desc.substring(Math.max(desc.indexOf("."), 0) + 1, desc.length());
					row.put("desc", desc.trim());

					row.put("val", Double.valueOf(term.getValue()));
					incomeStatements.get(period).add(new JsonObject(row.encode()));
				}

				periodNum++;
			}

		}

		if (periods == null) {
			throw new Exception("Bilanço periodları bulunamadı.");
		}

		JsonObject activetable = new JsonObject();
		for (Entry<String, List<JsonObject>> activeEntry : incomeStatements.entrySet()) {
			activetable.put(activeEntry.getKey(), activeEntry.getValue());
		}

		return activetable;
	}

}
