package com.approok.core.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;

import org.junit.jupiter.api.Test;

class AppRookUUIDTest {

	@Test
	void exposesAPublicNoArgConstructor() throws ReflectiveOperationException {
		assertNotNull(AppRookUUID.class.getConstructor().newInstance());
	}

	@Test
	void rendersTwoLowercaseHexDigitsPerByte() {
		byte[] bytes = { 0, 0x0a, 0x7f, (byte) 0x80, (byte) 0xff };
		assertEquals("000a7f80ff", AppRookUUID.toHex(bytes));
		assertEquals(WiUUID.toHex(bytes), AppRookUUID.toHex(bytes));
		assertEquals("", AppRookUUID.toHex(new byte[0]));
	}

	@Test
	void rejectsNullInputLikeWiUUID() {
		assertThrows(NullPointerException.class, () -> WiUUID.toHex(null));
		assertThrows(NullPointerException.class, () -> AppRookUUID.toHex(null));
	}

	@Test
	void preservesTimeBasedUuidVersionAndVariant() {
		UUID id = AppRookUUID.timeBasedUUID();
		assertEquals(1, id.version());
		assertEquals(2, id.variant());
	}

	@Test
	void generatesRandomVersionFourUuids() {
		UUID id = AppRookUUID.randomUUID();
		assertEquals(4, id.version());
		assertEquals(2, id.variant());
	}

	@Test
	void generatesAKeyWith64LowercaseHexDigits() {
		String key = AppRookUUID.getUniqKey();
		assertNotNull(key);
		assertTrue(key.matches("[0-9a-f]{64}"));
	}
}
