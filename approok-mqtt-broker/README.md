# MQTT broker

## MQTT 5 bağlantı önizlemesi

Aynı dinleyicide MQTT 3.1.1 ile birlikte MQTT 5 bağlantılarını denemek için `mqttBrokerConfig` içinde şu protokol profilini seçin.

```json
{
  "protocols": ["3.1.1", "5"]
}
```

MQTT 5 istemcisi bir `Client ID` gönderir. `Clean Start=1` önceki oturumu siler. `Clean Start=0` ile süre dolmadan aynı kimlikle bağlanan istemci `Session Present=1` alır ve abonelikleriyle bekleyen QoS 1 teslimatlarına devam eder. `Session Expiry` atlanırsa veya `0` ise oturum bağlantı kapanınca sona erer. Pozitif değer kapanıştan sonraki saklama süresini saniye olarak belirtir. `0xFFFFFFFF` süre sonu olmayan oturumdur. Pozitif süreyle açılan bir bağlantı `DISCONNECT` sırasında süreyi değiştirebilir.

Aynı dinleyicide iki protokol sürümü arasında tam konu adıyla QoS 0 ve QoS 1 yayın ve abonelikleri kullanılabilir. MQTT 5 istemcisinin bildirdiği Receive Maximum ve Maximum Packet Size giden teslimatlarda uygulanır. Bu dilim MQTT 5 PUBLISH paketlerinde boş özellik kümesini ve standart tam konu aboneliklerini kabul eder. Varsayılan protokol profili 3.1.1’dir.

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

Yalnız MQTT 3.1.1 kullanan kurulum journal şema sürümü 1 ile çalışır. MQTT 5 etkinleştirildiğinde broker journal’ı sürüm 2’ye yükseltir ve önceki oturumları süresiz olarak korur. Sürüm 2, saklama süresini ve gözlemlenen bağlantı kapanışı için mutlak sona erme zamanını saklar. Yeniden açılışta süresi dolmuş kayıtlar kota hesabından önce temizlenir. Broker çökme anında açık olan bağlantının kapanış zamanını kaydedemediyse süre kurtarmada başlar.

Eski broker’a dönmek için önce bu sürümü yalnız MQTT 3.1.1 etkin olacak şekilde aynı journal ile başlatın. Broker, hâlâ süreli oturum varsa şema sürümü 2’yi korur. Bu oturumlar süreleri dolduğunda veya MQTT 5 bağlantıları üzerinden `Session Expiry=0` ile kapatıldığında, sonraki 3.1.1 açılışı journal’ı sürüm 1’e döndürür. Bu broker’ı durdurduktan sonra `broker.db` üzerinde `PRAGMA user_version;` sonucunun `1` olduğunu doğrulayın ve eski broker’ı başlatın.

Journal, aynı iş parçacığındaki yazımları kısa ve sınırlı gruplarda SQLite WAL `synchronous=FULL` ile commit eder. Yayıncı PUBACK'i, kalıcı alıcılara ait bekleyen teslimatların commit'i tamamlanınca gönderilir. İlk gönderim durumu da paket sokete yazılmadan önce commit edilir. Böylece yeniden başlatıldığında broker aynı Paket Kimliğiyle tekrar gönderebilir. Abone PUBACK'inin ardından aynı bağlantıdaki PINGRESP, teslimat kaydının silinmesine ilişkin commit tamamlanınca döner. Bu son sıralama AppRook'un kurtarma garantisidir.

Journal modunda tek bir iş parçacığı protokol durumunu ve disk işlemlerini sıralar. `limits.maxPendingFanoutJobs` ve `limits.maxPendingFanoutBytes`, bu iş parçacığını bekleyen giriş paketlerinin adedini ve MQTT baytlarını da ayrı bir bütçede sınırlar. Bütçe dolunca fazla paketi gönderen bağlantı kapatılır. Yazma hatasında broker hatayı kaydeder, dinleyicileri ve bağlantıları kapatır. Disk sorunu giderilince uygulamayı aynı klasörle yeniden başlatın.

Kapanışta yeni iş kabulü durur. Son commit başarısız olursa `stopApplication` hatayı bildirir ve temizlik tamamlanır. Etkin disk çağrısı veya temizlik `store.stopTimeoutMillis` süresini aşarsa `stopApplication` çağırana `TimeoutException` ile döner. Varsayılan süre 5000 ms'dir. Temizlik arka planda sürer ve veritabanı kapandıktan sonra dizin kilidi bırakılır. Daha sonraki bir `stopApplication` çağrısı aynı temizliğin güncel sonucunu alır.
