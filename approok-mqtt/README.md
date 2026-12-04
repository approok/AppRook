# AppRook MQTT istemcisi

`com.approok:approok-mqtt`, AppRook uygulamasını dışarıda çalışan bir MQTT 3.1.1 veya MQTT 5 broker’ına bağlar. Uygulama topic adlarını JSON’da tanımlar ve Java kodunda takma adları kullanır. Bağımlılık, AppRook uygulamasının Maven POM’una eklenir. HiveMQ istemcisinin shaded paketi MQTT taşımasını kendi Netty sürümüyle çalıştırır.

[MqttSensorExample](src/test/java/com/approok/mqtt/MqttSensorExample.java) bir sensör ölçümünü `plant/sensor-07/temperature` topic’ine yayınlar. `plant/+/temperature` abonesi aynı `eventId` değerini işleyince örnek tamamlanır. [MQTT 5](src/test/resources/mqtt/sensor-mqtt5.json) ve [MQTT 3.1.1](src/test/resources/mqtt/sensor-mqtt311.json) profilleri aynı Java API’sini kullanır.

```java
var mqtt = MqttClient.create(app, MqttConfig.of(app.appConfig().getJsonObject("mqtt")));
var subscribed = mqtt.subscribe("temperatureIn", delivery -> {
    JsonObject reading = delivery.json();
    return saveReading(reading);
});
mqtt.start().onFailure(this::reportMessagingFailure);
subscribed.onSuccess(subscription -> {
    var reading = new JsonObject().put("eventId", eventId).put("celsius", 22.5);
    mqtt.publish("temperatureOut", MqttMessage.json(reading))
        .onSuccess(this::recordPublishReceipt)
        .onFailure(this::reportMessagingFailure);
}).onFailure(this::reportMessagingFailure);
mqtt.completion().onFailure(this::reportMessagingFailure);
```

- Her `MqttClient` bir bağlantıyı ve bir `clientId` değerini yönetir. İlk bağlantı denemesi `start()` üzerinden sonuçlanır. Kurulu bağlantı koparsa istemci artan bekleme süresiyle tekrar bağlanır. Geri dönen oturumun abonelikleri devam eder. Broker oturumu kaybolduysa abonelikler yeniden kurulur.
- `subscribe` bağlantıdan önce çağrılabilir ve broker SUBACK’ini bekler. Önceden kurulmuş bir oturumdaki bekleyen teslimatlar SUBACK’ten önce işleyiciye ulaşabilir. İşleyiciler AppRook worker grubunda çalışır ve asenkron işin sonucunu döndürür. Bir mesaj birden fazla yerel filtreyle eşleşirse bütün eşleşen işleyicilerin başarıyla tamamlanması beklenir.
- QoS 1 yayın makbuzu broker PUBACK’ini, QoS 0 makbuzu yerel soket yazımını ifade eder. MQTT 5 makbuzu varsa numeric PUBACK reason code’u taşır. `MqttPublishException.Outcome.UNKNOWN_OUTCOME` alan gönderici aynı işi tekrar deneyecekse uygulama düzeyinde idempotent bir kimlik kullanır. Bağlantı yokken yeni yayın kuyruğa alınmaz.
- QoS 1 teslimi, işleyiciler başarılı olduğunda onaylanır. İşleyici hatası istemciyi kapatır ve `completion()` üzerinden görünür. Kalıcı oturumda broker onaysız mesajı yeniden teslim edebilir. Ağ kesintisinden sonra eski ve yeni işleyiciler aynı uygulama olayını görebilir. İşleyicinin `eventId` gibi bir anahtarla tekrar teslimi tolere etmesi gerekir.
- `limits` bekleyen yayın ve teslim adedini sınırlar. Yayın süre aşımına uğrarsa sürücü işlemi bitene kadar slot rezerve kalır. QoS 0 teslimi doluysa düşürülebilir ve `droppedQos0()` ile sayılır. Güvenilir bir gelen teslim için yer yoksa istemci hatayla kapanır.
- `subscription.cancel()` broker UNSUBACK’ini bekler. Uygulama kapanırken önce `mqtt.closeAsync()` tamamlanmalı, ardından AppRook context durdurulmalıdır. Bu kapanış mevcut broker aboneliklerini korur ve tamamlanmamış işleyicileri beklemez. Kalıcı oturum yeniden açılırken gerekli işleyicileri bağlantıdan önce kaydedin.
- TLS için `"tls": {"enabled": true, "caCertificate": "/path/to/ca.pem"}` kullanılır. CA alanı atlanırsa JVM trust store kullanılır. Sunucu adı her iki durumda da doğrulanır. Broker kullanıcı bilgileri `username` ve `password` alanlarındadır. AppRook `ApplicationInitializer` ile yüklenen konfigürasyonda parola `$ENV(APP_MQTT_PASSWORD)` olarak verilebilir.

MQTT 3.1.1’de kalıcı oturum `session.cleanSession: false` ile, MQTT 5’te `session.cleanStart: false` ve pozitif `session.sessionExpirySeconds` ile yapılandırılır. MQTT 5’te `cleanStart: true` bir istemci örneğinin ilk bağlantısında oturumu sıfırlar. Pozitif expiry varsa otomatik yeniden bağlantı oturumu sürdürmeye çalışır.

## Mosquitto ile çalıştırma

Yerel Mosquitto’yu başlatın ve AppRook kök dizininde aşağıdaki komutu çalıştırın. İki JSON profiliyle de sensör örneği ve gerçek broker akışı sınanır.

```shell
mosquitto -p 1883
mvn -pl approok-mqtt -am "-Dmqtt.port=1883" "-Dtest=MqttMosquittoTest#sensorRoundTrip" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

Tüm broker senaryoları için test adı filtresini kaldırın. TLS testi için `mqtt.tls.port` ve `mqtt.tls.ca` JVM parametrelerini verin. Kimlik doğrulama ve ACL testleri `mqtt.auth.port`, `APPROOK_MQTT_TEST_USERNAME` ve `APPROOK_MQTT_TEST_PASSWORD` ile etkinleşir. Bu test broker’ı `approok/mqtt-it/#` için erişime izin vermeli ve `denied/approok-mqtt` yayınını reddetmelidir.
