package provider.test;

import java.io.File;
import java.io.IOException;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.approok.core.json.JsonObject;
import com.approok.core.utils.FileUtil;
import com.approok.provider.couchbase.CouchBaseConnectionOptions;

public class couchBaseTest {
	

	public void testConnectionOptions() {
		
		try {
			JsonObject data = FileUtil.readFile(new File("resources/test-config.json")).toJsonObject();
			CouchBaseConnectionOptions couchConnOps = new CouchBaseConnectionOptions();
			List<String> hosts = data.getJsonObject("DWHConnectionInfo").getJsonArray("hosts").asList();				
			couchConnOps.setHosts(hosts);
			couchConnOps.buildURL();
			
		} catch (IOException e) {			
			e.printStackTrace();
		}
	}
}