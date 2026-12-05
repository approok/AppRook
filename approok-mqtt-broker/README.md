# MQTT broker

## MQTT 5 bağlantı önizlemesi

Aynı dinleyicide MQTT 3.1.1 ile birlikte MQTT 5 bağlantılarını denemek için `mqttBrokerConfig` içinde şu protokol profilini seçin.

```json
{
  "protocols": ["3.1.1", "5"]
}
```

MQTT 5 önizlemesi, açık bir Client ID, `Clean Start=1` ve `Session Expiry=0` ile `CONNECT/CONNACK`, `PING` ve normal `DISCONNECT` akışını kapsar. `Session Expiry` alanı atlandığında 0 kullanılır. Aynı dinleyicide iki protokol sürümü arasında tam konu adıyla QoS 0 ve QoS 1 yayın ve abonelikleri kullanılabilir. MQTT 5 istemcisinin bildirdiği Receive Maximum ve Maximum Packet Size giden teslimatlarda uygulanır. Bu dilim MQTT 5 PUBLISH paketlerinde boş özellik kümesini ve standart tam konu aboneliklerini kabul eder. Varsayılan protokol profili 3.1.1’dir.

QoS 1 fan-out sırasında kota dolarsa MQTT 5 yayıncı bağlantısı Quota Exceeded koduyla kapanır. Yayıncı bu paket için PUBACK almaz. Kota hatasından önce diğer alıcılara yapılan teslimatlar geçerlidir.

## Depolama

`MqttBrokerApp` varsayılan olarak oturumları bellekte tutar. Tek düğümde süreç yeniden başladığında MQTT 3.1.1 QoS 1 teslimatlarını sürdürmek için uygulamanın `mqttBrokerConfig` bölümünde journal profilini seçin.

```json
{
  "store": {
    "type": "journal",
    "directory": "./data/mqtt"
  }
}
```

Journal dağıtımının çalışma zamanı sınıf yoluna `org.xerial:sqlite-jdbc:3.54.1.0` ekleyin. Aynı sürücüyü sağlayan AppRook SQLite provider bağımlılığı da yeterlidir. Bu bağımlılık broker modülünde opsiyoneldir. Java 25 sınıf yolu dağıtımında sürücünün yerel kütüphanesi için `--enable-native-access=ALL-UNNAMED` kullanılabilir.

Klasör yazılabilir yerel diskte olmalıdır. Bir broker klasörü aynı anda tek başına kullanır. AppRook, sürümlü oturum, abonelik ve teslimat tablolarını SQLite WAL üzerinde tutar. Başlangıçta kurtarma ve kota kontrolleri tamamlanınca dinleyicileri açar.

Journal, aynı iş parçacığındaki yazımları kısa ve sınırlı gruplarda SQLite WAL `synchronous=FULL` ile commit eder. Yayıncı PUBACK'i, kalıcı alıcılara ait bekleyen teslimatların commit'i tamamlanınca gönderilir. İlk gönderim durumu da paket sokete yazılmadan önce commit edilir. Böylece yeniden başlatıldığında broker aynı Paket Kimliğiyle tekrar gönderebilir. Abone PUBACK'inin ardından aynı bağlantıdaki PINGRESP, teslimat kaydının silinmesine ilişkin commit tamamlanınca döner. Bu son sıralama AppRook'un kurtarma garantisidir.

Journal modunda tek bir iş parçacığı protokol durumunu ve disk işlemlerini sıralar. `limits.maxPendingFanoutJobs` ve `limits.maxPendingFanoutBytes`, bu iş parçacığını bekleyen giriş paketlerinin adedini ve MQTT baytlarını da ayrı bir bütçede sınırlar. Bütçe dolunca fazla paketi gönderen bağlantı kapatılır. Yazma hatasında broker hatayı kaydeder, dinleyicileri ve bağlantıları kapatır. Disk sorunu giderilince uygulamayı aynı klasörle yeniden başlatın.

Kapanışta yeni iş kabulü durur. Son commit başarısız olursa `stopApplication` hatayı bildirir ve temizlik tamamlanır. Etkin disk çağrısı veya temizlik `store.stopTimeoutMillis` süresini aşarsa `stopApplication` çağırana `TimeoutException` ile döner. Varsayılan süre 5000 ms'dir. Temizlik arka planda sürer ve veritabanı kapandıktan sonra dizin kilidi bırakılır. Daha sonraki bir `stopApplication` çağrısı aynı temizliğin güncel sonucunu alır.
