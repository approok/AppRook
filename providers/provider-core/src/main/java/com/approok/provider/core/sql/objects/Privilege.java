package com.approok.provider.core.sql.objects;

import com.approok.core.json.JsonObject;
import com.approok.provider.core.sql.types.DBObjectType;


/**
 * Describes a reported JDBC table grant, including the grantor, grantee and privilege name.
 * Use the grantable flag to inspect whether the database reported that it can be delegated.
 */
public class Privilege implements DBObject {

	/** Creates a privilege with default field values. */
	public Privilege() {
	}

	/**
	 * TABLE_CAT table catalog (may be null)
	 */
	private String catalog;

	/**
	 * Table schema (may be null)
	 */
	private String schemaName;

	/**
	 * TABLE_NAME table name
	 */
	private String tableName;

	/**
	 * GRANTOR Grantor of access (may be null)
	 */
	private String grantor;

	/**
	 * GRANTEE grantee of access
	 */
	private String grantee;

	/**
	 * PRIVILEGE Name of access (SELECT,INSERT, UPDATE, REFERENCES, ...)
	 */
	private String privilege;

	/**
	 * IS_GRANTABLE "YES" if grantee is permittedto grant to others; "NO" if not;
	 * null if unknown
	 */

	private String isGrantable;

	/** {@inheritDoc} */
	public DBObjectType getType() {
		return DBObjectType.PRIVILEGE;
	}

	/**
	 * For unique hasCode for stream operations
	 */

	@Override
	public int hashCode() {
		return (getCatalog() + getSchemaName() + getTableName() + getGrantee() + getGrantor() + getPrivilege())
				.hashCode();
	}

	@Override
	public boolean equals(Object obj) {
		if (this == obj)
			return true;
		if (obj == null)
			return false;
		if (getClass() != obj.getClass())
			return false;
		if (this.hashCode() != obj.hashCode())
			return false;
		return true;
	}

	/**
	 * Converts the jsonObject defined as below to the Privilege
	 * <ul>
	 * <li>1.TABLE_CAT String => table catalog (may be null)</li>
	 * <li>2.TABLE_SCHEM String => table schema (may be null)</li>
	 * <li>3.TABLE_NAME String => table name</li>
	 * <li>4.GRANTOR String => grantor of access (may be null)</li>
	 * <li>5.GRANTEE String => grantee of access</li>
	 * <li>6.PRIVILEGE String => name of access (SELECT,INSERT, UPDATE, REFERENCES,
	 * ...)</li>
	 * <li>7.IS_GRANTABLE</li>
	 * </ul>
	 *
	 * @param jsonObject JSON object containing the input fields
	 * @return the resulting privilege
	 */
	public static Privilege fromRawJson(JsonObject jsonObject) {

		try {
			Privilege privilege = new Privilege();
			privilege.setCatalog(jsonObject.getString("TABLE_CAT"));
			privilege.setSchemaName(
					jsonObject.getString("TABLE_SCHEM").isBlank() ? "" : jsonObject.getString("TABLE_SCHEM"));
			privilege.setTableName(
					jsonObject.getString("TABLE_NAME").isBlank() ? "" : jsonObject.getString("TABLE_NAME"));
			privilege.setGrantor(jsonObject.getString("GRANTOR").isBlank() ? "" : jsonObject.getString("GRANTOR"));
			privilege.setGrantee(jsonObject.getString("GRANTEE").isBlank() ? "" : jsonObject.getString("GRANTEE"));
			privilege
					.setPrivilege(jsonObject.getString("PRIVILEGE").isBlank() ? "" : jsonObject.getString("PRIVILEGE"));
			privilege.setIsGrantable(
					jsonObject.getString("IS_GRANTABLE").isBlank() ? "" : jsonObject.getString("IS_GRANTABLE"));
			return privilege;
		} catch (Exception e) {
			e.printStackTrace();
			return null;
		}
	}

	/**
	 * Returns the catalog.
	 *
	 * @return the catalog
	 */
	public String getCatalog() {
		return catalog;
	}

	/**
	 * Sets the catalog.
	 *
	 * @param catalog the catalog to set
	 */
	public void setCatalog(String catalog) {
		this.catalog = catalog;
	}

	/**
	 * Returns the JDBC schema name.
	 *
	 * @return the schema
	 */
	public String getSchemaName() {
		return schemaName;
	}

	/**
	 * Sets the JDBC schema name.
	 *
	 * @param schema the schema to set
	 */
	public void setSchemaName(String schema) {
		this.schemaName = schema;
	}

	/**
	 * Returns the table name.
	 *
	 * @return the tableName
	 */
	public String getTableName() {
		return tableName;
	}

	/**
	 * Sets the table name.
	 *
	 * @param tableName the tableName to set
	 */
	public void setTableName(String tableName) {
		this.tableName = tableName;
	}

	/**
	 * Returns the grantor.
	 *
	 * @return the grantor
	 */
	public String getGrantor() {
		return grantor;
	}

	/**
	 * Sets the grantor.
	 *
	 * @param grantor the grantor to set
	 */
	public void setGrantor(String grantor) {
		this.grantor = grantor;
	}

	/**
	 * Returns the grantee.
	 *
	 * @return the grantee
	 */
	public String getGrantee() {
		return grantee;
	}

	/**
	 * Sets the grantee.
	 *
	 * @param grantee the grantee to set
	 */
	public void setGrantee(String grantee) {
		this.grantee = grantee;
	}

	/**
	 * Returns the privilege.
	 *
	 * @return the privilege
	 */
	public String getPrivilege() {
		return privilege;
	}

	/**
	 * Sets the privilege.
	 *
	 * @param privilege the privilege to set
	 */
	public void setPrivilege(String privilege) {
		this.privilege = privilege;
	}

	/**
	 * Returns the is grantable.
	 *
	 * @return the isGrantable
	 */
	public String getIsGrantable() {
		return isGrantable;
	}

	/**
	 * Sets the is grantable.
	 *
	 * @param isGrantable the isGrantable to set
	 */
	public void setIsGrantable(String isGrantable) {
		this.isGrantable = isGrantable;
	}

}
