package provider.test;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import com.approok.core.app.EventBusApplication;
import com.approok.core.app.AppRookConfig;
import com.approok.provider.DataSourceProviderBuilder;
import com.approok.provider.core.sql.types.ConnectionType;
import com.approok.provider.core.sql.types.LetterCaseType;
import com.approok.provider.oracle.OracleConnectionOptions;
import com.approok.provider.oracle.OracleConnectionPool;
import com.approok.provider.oracle.OracleProvider;
import com.approok.security.Cipher;

public class TestOracleDB {


	

	public void testConnectionNoUser() {

		EventBusApplication application = new EventBusApplication("test", AppRookConfig.defaultConfig());

		OracleConnectionOptions oracleConnectionOptions = new OracleConnectionOptions();
		oracleConnectionOptions.setHost(java.util.Objects.requireNonNull(System.getenv("WILABS_ORACLE_HOST"), "Set WILABS_ORACLE_HOST"));
		oracleConnectionOptions.setPort(1521);
		oracleConnectionOptions.setServiceName(java.util.Objects.requireNonNull(System.getenv("WILABS_ORACLE_SERVICE"), "Set WILABS_ORACLE_SERVICE"));
		oracleConnectionOptions.setUser(java.util.Objects.requireNonNull(System.getenv("WILABS_ORACLE_USER"), "Set WILABS_ORACLE_USER"));
		oracleConnectionOptions.setPassword(java.util.Objects.requireNonNull(System.getenv("WILABS_ORACLE_PASSWORD"), "Set WILABS_ORACLE_PASSWORD"));
	 //   oracleConnectionOptions.setUseOraclePooledConnection(true);
		oracleConnectionOptions.setDriverType("thin");
		
		Cipher a;

		DataSourceProviderBuilder.sqlProvider().setContext(application).setConnectionType(ConnectionType.Oracle)
		.withDefaultColumnLetterCase(LetterCaseType.LOWER)
				.setSqlConnectionPool(new OracleConnectionPool(application, oracleConnectionOptions, 15, true)).build(res -> {
					if (res.succeeded()) {
						System.out.println("Succesfully conntected to Oracle -> localhost:1521");
						AtomicInteger atomicInteger = new AtomicInteger(0);
						for (int i = 0; i < 1000; i++) {
					
								((OracleProvider) res.result()).executeQuery("select * from reports ", r -> {
									if (r.succeeded()) {
										System.out.println(r.result());
										assertTrue(true);
									} else {
										r.cause().printStackTrace();
										assertTrue(true);
									}
								});
					
							
						};

					} else {
						assertTrue(false);
						res.cause().printStackTrace();
					}
				});


		while (true) {
			try {
				Thread.sleep(100);
			} catch (InterruptedException e) {
				// TODO Auto-generated catch block
				e.printStackTrace();
			}
			
		}

	}

}
