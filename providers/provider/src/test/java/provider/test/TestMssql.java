package provider.test;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.sql.SQLException;
import java.util.Arrays;

import org.junit.jupiter.api.Test;

import com.approok.core.app.EventBusApplication;
import com.approok.core.app.AppRookConfig;
import com.approok.provider.DataSourceProviderBuilder;
import com.approok.provider.core.sql.QueryParameter;
import com.approok.provider.core.sql.types.ConnectionType;
import com.approok.provider.mssql.MsSQLConnectionOptions;
import com.approok.provider.mssql.MsSQLConnectionPool;
import com.approok.security.Cipher;

public class TestMssql {


	public static void main(String[] args) {
		testConnectionNoUser();
	}

	public static void testConnectionNoUser() {

		EventBusApplication application = new EventBusApplication("test", AppRookConfig.defaultConfig());

		MsSQLConnectionOptions msSQLConnectionOptions = new MsSQLConnectionOptions();
		msSQLConnectionOptions.setHost(java.util.Objects.requireNonNull(System.getenv("WILABS_MSSQL_HOST"), "Set WILABS_MSSQL_HOST"));
		msSQLConnectionOptions.setPort(1433);
		msSQLConnectionOptions.setUser(java.util.Objects.requireNonNull(System.getenv("WILABS_MSSQL_USER"), "Set WILABS_MSSQL_USER"));
		msSQLConnectionOptions.setDatabase(java.util.Objects.requireNonNull(System.getenv("WILABS_MSSQL_DATABASE"), "Set WILABS_MSSQL_DATABASE"));
		msSQLConnectionOptions.setPassword(java.util.Objects.requireNonNull(System.getenv("WILABS_MSSQL_PASSWORD"), "Set WILABS_MSSQL_PASSWORD"));

		 
		Cipher cipher = new Cipher(new File(java.util.Objects.requireNonNull(System.getenv("WILABS_PUBLIC_KEY_FILE"), "Set WILABS_PUBLIC_KEY_FILE")), new File(java.util.Objects.requireNonNull(System.getenv("WILABS_PRIVATE_KEY_FILE"), "Set WILABS_PRIVATE_KEY_FILE")), "RSA");
		cipher.init("RSA");
		DataSourceProviderBuilder.sqlProvider().setContext(application).setConnectionType(ConnectionType.MsSQL)
				.withCipher(cipher)
				.setSqlConnectionPool(new MsSQLConnectionPool(application, msSQLConnectionOptions, 2, true)).build(res -> {  
					

			
									
									System.out.println("Succesfully conntected to Mssql -> localhost:1521");

									String query = """
			                                select t.id,
			                                       t.consent_id,
			                                       t.status,
			                                       t.ops_order,
			                                       t.transaction_type,
			                                       c.tax_number,
			                                       t.source_node_id,
			                                       t.start_date,
			                                       f.file_name,
			                                       source_node.name source_node_name,
			                                       t.target_node_id,
			                                       target_node.name target_node_name
			                                from transactions t
			                                         left join files f on t.id = f.transaction_id
			                                         inner join consents c on t.consent_id = c.id
			                                         inner join nodes source_node on t.source_node_id = source_node.id
			                                         inner join nodes target_node on t.target_node_id = target_node.id
			                                 and source_node.id = 'fbc9ac8e-b31e-407a-99a1-20c30e08cdf2' and t.start_date between  '2022-01-01' and '2026-01-01'
			                                order by t.created_datetime desc
			                                                            """;
									
									res.result().executeQuery(query,  r -> {

										if (r.succeeded()) {
											long time =System.currentTimeMillis();
											System.out.println(r.result().getDuration() );
											System.out.println( r.result().toJsonArray(Arrays.asList("name"),cipher));
											System.out.println("time->"+(System.currentTimeMillis()-time));

											assertTrue(true); 
										} else {
											r.cause().printStackTrace();
											assertTrue(false);
										}

									});

					
				});

	}

}
