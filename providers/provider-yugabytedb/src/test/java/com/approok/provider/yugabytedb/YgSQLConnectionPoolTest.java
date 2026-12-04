package com.approok.provider.yugabytedb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import com.yugabyte.ysql.YBClusterAwareDataSource;

class YgSQLConnectionPoolTest {

	@Test
	void configuresClusterAwareDataSourceWithAdditionalEndpoints() throws Exception {
		YgSQLConnectionOptions options = new YgSQLConnectionOptions();
		options.setHost("10.0.0.1");
		options.setPort(5433);
		options.setDatabase("finbind");
		options.setUser("finbind_app");
		options.setPassword("secret");
		options.setConnectTimeOut(12);
		options.setSocketTimeout(30);
		options.setTcpKeepAlive(true);
		options.setAdditionalEndpoints("10.0.0.2:5433,10.0.0.3:5433");
		options.setGeoLocations("cloud.region.zone1,cloud.region.zone2");
		options.buildURL();

		YgSQLConnectionPool pool = new YgSQLConnectionPool(null, options, 1, false);
		YBClusterAwareDataSource dataSource = pool.createDataSource();

		assertTrue(dataSource.getUrl().startsWith(
				"jdbc:yugabytedb://10.0.0.1:5433,10.0.0.2:5433,10.0.0.3:5433/finbind?"));
		assertEquals("finbind_app", dataSource.getUser());
		assertEquals("secret", dataSource.getPassword());
		assertTrue(dataSource.getLoadBalance());
		assertEquals(12, dataSource.getConnectTimeout());
		assertEquals(30, dataSource.getSocketTimeout());
		assertTrue(dataSource.getTcpKeepAlive());
		assertEquals("cloud.region.zone1,cloud.region.zone2", dataSource.getTopologyKeys());
	}
}
