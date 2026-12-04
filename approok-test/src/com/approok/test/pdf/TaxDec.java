package com.approok.test.pdf;

import java.io.File;

import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.tuple.Pair;

import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;

/**
 * Extracts fields from a tax declaration template. Prepare the document with {@link #init()}
 * before parsing.
 */
public class TaxDec extends AbstractPdfParser {

	/**
	 * Opens the sample document and prepares extraction settings.
	 *
	 * @param file local PDF matching the declaration template
	 */
	public TaxDec(File file) {
		super(file);
	}

	@Override
	public void parse(Handler<AsyncResult<JsonObject>> handler) {
		try {
			JsonObject taxDec = new JsonObject();
			String year = searchTerm(" Yılı ", 0, 1, 1).get(0);
			taxDec.put("year", year);

			String period = searchTerm(" Dönem ", 0, 2, 1).get(0);
			taxDec.put("period", year + "-" + StringUtils.leftPad(period.substring(0, 1), 2, "0"));

			String taxNum = searchTerm("Vergi Kimlik Numarası ", 0, 1, 1).get(0);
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

			int taxDecLineEnd = getLineNumber("BRÜT KAZANÇ DAĞILIMI", 1);

			JsonObject taxNotices = new JsonObject();
			for (int i = taxDecLineStart + 1; i < taxDecLineEnd; i++) {
				Pair<String, String> term = getFirstTermNumericVal(i);
				if (term != null) {
					taxNotices.put(term.getKey().trim(), Double.valueOf(term.getValue()));
				}
			}

			taxDec.put("taxNotices", taxNotices);

			int activityProfitLineStart = getLineNumber("Faaliyet Kodu", 1) + 1;

			int activityProfitLineEnd = getLineNumber("Beyannamenin Hangi Sıfatla Verildiği", 1);

			JsonArray activityProfits = new JsonArray();
			for (int i = activityProfitLineStart; i < activityProfitLineEnd; i++) {
				JsonObject activityProfit = new JsonObject();
				activityProfit.put("activityCode", getTerm(i, 0));
				activityProfit.put("grossSalesAmount", convertBigDecimal(getTerm(i, 1), ",", "."));
				activityProfits.add(activityProfit);
			}
			taxDec.put("activityProfits", activityProfits);

			int incomeStatementStart = getLineNumber("TEK DÜZEN HESAP PLANINA UYGUN GELİR TABLOSU ", 1);
			int incomeStatementEnd = getLineNumber("Dönem Net Karı veya Zararı", 1);

			JsonArray incomeStatements = new JsonArray();
			String newGroup = "";
			for (int i = incomeStatementStart + 1; i < incomeStatementEnd; i++) {

				Pair<String, String> term = getFirstTermNumericVal(i, ". ");

				if (term != null) {

					int level = getRawData()[i].startsWith(". ") ? 2 : 1;
					String desc = term.getKey();

					if (!desc.contains(".")) {
						newGroup = "";
						for (String word : desc.split(" ")) {
							newGroup += word.substring(0, 1).toUpperCase();
						}
					} else {
						newGroup = level == 1 ? getRawData()[i].substring(0, 3).trim().replace(".", "") : newGroup;
						desc = desc.substring(2, desc.length()).trim();
					}

					JsonObject row = new JsonObject();
					row.put("level", level);
					row.put("group", newGroup);
					row.put("decl", desc);
					row.put("val", Double.valueOf(term.getValue()));
					incomeStatements.add(row);
				}
			}
			taxDec.put("incomeStatement", new JsonObject().put(year, incomeStatements));
			handler.handle(Future.succeededFuture(taxDec));
		} catch (Exception e) {
			handler.handle(Future.failedFuture(e));
		}
	}

}
