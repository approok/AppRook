# AppRook cache yapılandırma sözleşmesi

Mevcut davranışlar `main` üzerindeki `4c1012c8` kaynak koduna dayanır. [Gerçek parçalama](#gerçek-parçalama-sözleşmesi) bölümü uygulama öncesi tasarım sözleşmesidir. Oradaki alan adları ve başlangıç değerleri öneridir.

## Mevcut yapılandırma

| Kapsam | Giriş noktası | Ne zaman uygulanır? |
| --- | --- | --- |
| Cache ve kuyruk | `CacheConfig`, `QueueCacheConfig`, `CacheGroup`, `CacheReplicationConfig` | `Caching.createOrGetCache` veya `createOrGetQueueCache` çağrısından önce. Aynı adla kayıtlı bir cache varsa mevcut tanım kullanılır. |
| Çalışma zamanı ve store kaynakları | `AppRookConfig` veya uygulama JSON’undaki `appRookConfig` | Uygulama başlatılırken. WAL dizini ve sorgu limitleri düğüm bazındadır. |
| Cluster taşıması | `ClusterConfig.getCommunicationSpiConfig()` veya `clusterConfig.communicationSpiConfig` | Cluster bağlantıları açılmadan önce. |
| Tek çağrı | `CacheQuery`, `AggregateOptions`, snapshot sayımı için `AggregateLimits` | İşlem çağrısında. Skaler sayımda alıcı store kendi sınırlarını da uygular. |

İsimli cache’ler Java API’sinden kaydedilir. Cluster, cache türünü, adını, `config` nesnesini ve primary bilgisini kendi cache tanımı olarak JSON üzerinden iletir. Bu tanım uygulamanın başlangıç JSON’undaki `appRookConfig` bölümünden ayrı bir sözleşmedir. Çalışan bir cache’in ayar nesnesini değiştirmenin düğümler arasında eşzamanlı uygulanması mevcut API’nin garantileri arasında yer almaz. [Kayıt](../src/main/java/com/approok/cache/Caching.java) · [Cluster cache tanımı](../src/main/java/com/approok/cache/Cache.java) · [Uygulama yapılandırması](../../approok-app/src/main/java/com/approok/app/ApplicationInitializer.java)

### Cache yerleşimi

| Alan | Varsayılan | Davranış |
| --- | --- | --- |
| `name` | Kurulumda verilmesi gerekir | Uygulama registry’sindeki cache adı. WAL etkinse günlük dosyası bu ada göre seçilir. |
| `cacheMode` | `REPLICATED` | `LOCAL` düğüm içinde çalışır. `REPLICATED` kayıtları `cacheGroup` ile seçilen store’lara kopyalar. Mevcut `PARTITIONED` aynı tam kopyalama modelini `storeGroup` ile seçilen store’larda uygular. |
| `cacheGroup` | `null` | `REPLICATED` için store uygunluğunu seçer. `null` tüm aday düğümlere uyar. |
| `storeGroup` | `null` | Mevcut `PARTITIONED` için store uygunluğunu seçer. `null` tüm aday düğümlere uyar. |
| `valueType` | Ad alan kurucuda `Object.class`, boş kurucuda `null` | Cache tanımındaki Java değer sınıfı. Çalışma zamanı tip doğrulaması ve JSON değerinin dönüşümü ayrı davranışlardır. Örneğin `JsonObject` yazımı içeride `CompactDocument` kullanabilir. |
| `replication` | Yeni `CacheReplicationConfig` | Cache başına replikasyon ve alıcı makbuzu limitleri. |

`CacheGroup.nodeName`, `nodeType` ve `attribute` kolaylık metotları sırasıyla `nodeName`, `nodeType` ve `attName` / `attValue` alanlarını doldurur. Birden çok koşul kurulursa düğüm hepsine uymalıdır. Attribute karşılaştırması, örnekteki `"true"` gibi string değerle yapılır. Store grubu bir yerleşim filtresidir. Erişim yetkileri uygulama ve cluster güven sınırlarında ayrıca ele alınır. [CacheConfig](../src/main/java/com/approok/cache/CacheConfig.java) · [CacheGroup](../src/main/java/com/approok/cache/CacheGroup.java)

```java
var inventory = new CacheConfig<String>("inventory")
    .setCacheMode(CacheMode.PARTITIONED)
    .setStoreGroup(CacheGroup.attribute("inventory-store", "true"));
var recentEvents = new QueueCacheConfig<String>("recent-events", QueueCapacityMode.ACCEPT_NEW, 1_000)
    .setCacheMode(CacheMode.LOCAL);
```

`inventory` ayarlarını `createOrGetCache`, `recentEvents` ayarlarını `createOrGetQueueCache` çağrısına verin.

Normal `put` yerel modda önceki değeri, dağıtık modda başarılı yazımdaki yeni değeri döndürür. Dağıtık yazım mevcut cache primary’sine gider ve uygun store’lara yayılır. `get(key)` her modda çağıran düğümün yerel map’ini okur. `query` ve `getAll` bir store’da yerel çalışır. Store olmayan çağıranda seçilen tek bir store’a gider. Hedef store bulunamazsa çağrı hata alır. Sıradan map cache için genel TTL, eviction ve kayıt/heap kapasitesi ayrı tasarım alanlarıdır. [WiCache](../src/main/java/com/approok/cache/WiCache.java) · [Yazma ve okuma](../src/main/java/com/approok/cache/CacheWrapper.java)

### Kuyruk kapasitesi

`QueueCacheConfig`, `CacheConfig` ayarlarına aşağıdaki alanları ekler.

| Alan veya politika | Varsayılan | Sözleşme |
| --- | --- | --- |
| `maxSize` | `1000` kayıt | Pozitif değer kapasiteyi belirler. `-1` kapasite kontrolünü kapatır. Setter diğer sayıları da kabul ettiği için uygulamanın yapılandırma doğrulaması `-1` veya pozitif değer kullanmalıdır. |
| `queueSizeMode` | `ACCEPT_NEW` | Dolu kuyrukta uygulanacak politika. |
| `ACCEPT_NEW` | — | Yerel veya cluster’sız kuyruğa yeni anahtar yazıldığında en eski kayıt çıkarılır. Mevcut anahtarın güncellenmesi mevcut kapasite yuvasını kullanır. Dağıtık legacy yol kapasiteye geldiğinde `CLEAR_ALL` dalına düşebilir. |
| `CLEAR_ALL` | — | Dolu kuyrukta `clear()` çağrısının ardından yeni kayıt yazılır. `clear()` bu çağrının yerel store’unu temizler. |
| `HOLD_EXISTING` | — | Dolu kuyruk mevcut kayıtları tutar. Bugünkü `put` / `putVal` sözleşmesinde bu red `null` ile bildirilir. |

Log Service’in açıkça çağırdığı `putValEvictingOldestLocal` kendi yerel taşma yoludur ve çıkarılan kayıt sayısını döndürür. WAL etkin, veriyi tutan primary’deki pozitif kapasiteli dağıtık `ACCEPT_NEW` kuyruğunun normal `PUT` yolu yerel yazımı ve seçilen tüm replika outbox kayıtlarını tek WAL işleminde kabul eder. Yetkili dağıtık tahliye seçimi ve kuyruk genelinde sıra ayrı geliştirmelerdir. [QueueCacheConfig](../src/main/java/com/approok/cache/QueueCacheConfig.java) · [Taşma politikaları](../src/main/java/com/approok/cache/QueueCache.java) · [Atomik WAL kabulü](../src/main/java/com/approok/cache/CacheReplicationQueue.java)

### Replikasyon, taşıma ve WAL

| Alan | Varsayılan | Birim ve davranış |
| --- | --- | --- |
| `replication.maxPendingEntries` | `10_000` | Cache başına bekleyen teslimat sayısı. Hedef sayısı arttıkça aynı yazım birden çok outbox girdisi oluşturabilir. |
| `replication.maxPendingBytes` | 64 MiB | Cache başına bekleyen serileştirilmiş mesaj baytı. |
| `replication.maxAttempts` | `8` | Teslimat denemesi sınırı. Deneme hakkı biten teslimat bloklu tutulabilir. |
| `replication.retryDelayMs` | `250` ms | İlk tekrar denemesinin taban gecikmesi. Retry zamanlaması jitter uygular. |
| `replication.maxRetryDelayMs` | `30_000` ms | Artan retry gecikmesinin tavanı. Başlangıç gecikmesini tavanın altında veya ona eşit seçin. |
| `replication.maxReceiptStreams` | `1024` | Store’un cache başına tuttuğu replikasyon akışı makbuzu üst sınırı. |
| `replication.maxReceiptBytes` | 64 MiB | Store’un makbuzlarda izlediği bayt bütçesi. |
| `communicationSpiConfig.connectTimeout` | `2000` ms | Cluster TCP bağlantısı açma süresi. |
| `communicationSpiConfig.messageResponseTimeout` | `1000` ms | Cluster mesajı yanıt süresi. Uçtan uca sorgu çalıştırma süresi ayrı bir bütçedir. |
| `appRookConfig.cachePersistenceDirectory` | `null` | Boş olmayan bir dizin dağıtık cache verisi, outbox, makbuz ve primary devir durumunun WAL ile saklanmasını etkinleştirir. `null` bellekte çalışır ve mevcut dosyaları korur. |
| `appRookConfig.cacheJournalMaxBytes` | 256 MiB | Cache başına WAL boyutu. En az 4.096 bayt. Compaction için geçici ikinci dosyaya yer gerekir. |

Replikasyon limitleri pozitif değer alır. Çevrimiçi hedefte yazım ACK bekler. Çevrimdışı hedefte outbox’a kabul edilen işlem başarılı dönebilir ve hedefe sonra ulaştırılır. WAL etkinse süreç yeniden başlatıldıktan sonra bekleyen işler tekrar okunabilir. `LOCAL` cache verisi bellekte kalır. Aynı cluster ve mantıksal düğüm kimliğini yeniden başlatırken aynı WAL kökünü kullanın. Eşzamanlı aynı isimli süreçler ayrı dizin veya volume kullanır. Mevcut primary devri eski outbox ve yerel tekrar oynatma hazır olana kadar yeni yazımı bekletebilir. Eski primary’nin tek diski erişilemiyorsa kurtarma bu diski bekleyebilir. [Replikasyon ayarları](../src/main/java/com/approok/cache/CacheReplicationConfig.java) · [Taşıma ayarları](../src/main/java/com/approok/core/socket/spi/CommunicationSpiConfig.java) · [WAL kılavuzu](cache-persistence.md) · [Primary devri](../src/main/java/com/approok/cache/CachePrimaryHandoff.java)

### Satır sorguları

| `CacheQuery` alanı | Varsayılan | Davranış |
| --- | --- | --- |
| `where` | `null` | `Q` ile oluşturulan anahtar veya değer filtresi. Boş filtre tüm kayıtları seçer. |
| `orderBy` | Belirtilmez | Bir veya daha çok `ASC` / `DESC` sıralama ölçütü. |
| `limit`, `offset` | Limitsiz, `0` | Satır sayısı ve atlanacak eşleşme. Evalüatör sayfalama değerlerini sıfırdan aşağıya düşürmez. |
| `pruneMatches`, `pruneTargets` | Kapalı, belirtilmez | `pruneMatches=true` ile etkinleşen iç içe sonuç budaması ve isteğe bağlı hedef yolları. |
| `aggregation` | Belirtilmez | `MIN_BY` / `MAX_BY` tek bir eşleşen satır seçebilir. Skaler `count...` ifadeleri `WiCache.aggregate` üzerinden yürütülür. |
| `resultType` | `null` | Sorgu tanımında yer alan metadata alanı. Mevcut satır evalüatörünün sonucu `EvalResult` tipindedir. Skaler API bu alanla gelen sorguyu reddeder. |

Satır sorgusu dönen sayfayı sınırlar. Store taraması, sonuç serileştirme maliyeti ve eşzamanlı satır sorgusu kabulü ayrı kaynak bütçeleridir. Bugünkü satır API’sinde bu üçü için ortak bir cache ayarı bulunmaz. [CacheQuery](../src/main/java/com/approok/cache/query/expr/CacheQuery.java) · [Satır evalüatörü](../src/main/java/com/approok/cache/query/eval/CacheQueryEvaluator.java)

### Skaler sayımlar

| Alan | Kapsam | Varsayılan |
| --- | --- | --- |
| `AggregateOptions.targetNodeId` | Tek çağrı | `null`. Dağıtık cache’te primary, `LOCAL` cache’te yerel store. Açık hedef mevcut bir store olmalıdır. |
| `AggregateOptions.limits` | Tek çağrı | Yeni `AggregateLimits`. Etkin her limit, istek değeri ile store tavanının küçüğüdür. |
| `appRookConfig.cacheAggregateMaxConcurrent` | Alıcı store | `4` kabul edilmiş istek. Worker’da bekleyen işler dahil. |
| `maxScannedEntries` | `AggregateLimits` ve `appRookConfig.cacheAggregateLimits` | `50_000` ziyaret edilen kayıt. |
| `maxDistinctEntries` | Aynı | `25_000` farklı skaler değer. |
| `maxDistinctBytes` | Aynı | 4 MiB, kanonik skaler değerlerin temsil boyutu. |
| `maxExecutionMillis` | Aynı | `2000` ms, worker bekleme süresi dahil kooperatif süre bütçesi. |

Skaler sınırlar pozitiftir. `COUNT`, `COUNT_FIELD` ve `COUNT_DISTINCT` tek store’da çalışır. Distinct limitleri yalnızca `COUNT_DISTINCT` içindir. Kapasite dolduğunda `BUSY`, diğer limitler aşıldığında ilgili işlem hatası döner. Protokol ayrıca JSON boyutunu, ifade derinliğini ve izin verilen filtre türlerini sınırlar. [Skaler sayım sözleşmesi ve protokol limitleri](cache-aggregates.md)

### Değişmez snapshot’lar

`appRookConfig.cacheSnapshotPolicy` yalnızca hedef düğümdeki READY snapshot özelliğini yönetir. Bu özellik, cluster’a yeni store katıldığında gönderilen normal cache snapshot’ından ayrıdır.

| `SnapshotPolicy` alanı | Varsayılan | Davranış |
| --- | --- | --- |
| `enabled` | `false` | Hedef, snapshot yayımlamayı ve yönetim çağrılarını kabul eder. |
| `maxRows` | `25_000` | Yayım başına satır. |
| `maxSerializedBytes` | 16 MiB | Başlık dahil yayım mesajı. Protokol tavanı da 16 MiB. |
| `maxSnapshotBytes` | 64 MiB | Görünüm başına tahmini çözülmüş veri boyutu. |
| `maxTotalBytes` | 128 MiB | Yerleşik görünümler ve ayrılmış yayım bütçesi toplamı. |
| `maxSnapshots` | `8` | Yüklenen ve başarısız scope’lar dahil ayrılabilen yuva sayısı. |
| `maxConcurrentPublishes` | `1` | Worker’da bekleyenler dahil kabul edilmiş yayım sayısı. |
| `maxPublishMillis` | `5000` ms | Worker bekleme süresi dahil kooperatif yayım süresi. |

Sayısal limitler pozitiftir. Hedef düğüm açıkça seçilir. READY, o hedefte yayımlanan değişmez kaydı tanımlar. Snapshot sayımı skaler kabul ve tarama bütçesini paylaşır. Yerel görünümler uygulama temizliği veya kapanışına kadar, uzak görünümler ayrıca sahip bağlantısının ömrüne bağlı kalır. Hedef restart olduğunda yeni bir yayım gerekir. [Snapshot yaşam döngüsü, istek seçenekleri ve protokol sınırları](cache-snapshots.md)

### Mevcut JSON örneği

Aşağıdaki bölümleri uygulamanın mevcut `appRookConfig` ve `clusterConfig` tanımlarına birleştirin. Örnek WAL’ı açar ve snapshot’ı varsayılan kapalı durumda bırakır.

```json
{
  "appRookConfig": {
    "contextThreadCount": 4,
    "workerThreadCount": 4,
    "cachePersistenceDirectory": "data/cache/store-1",
    "cacheJournalMaxBytes": 268435456,
    "cacheAggregateMaxConcurrent": 4,
    "cacheAggregateLimits": {
      "maxScannedEntries": 50000,
      "maxDistinctEntries": 25000,
      "maxDistinctBytes": 4194304,
      "maxExecutionMillis": 2000
    },
    "cacheSnapshotPolicy": {
      "enabled": false
    }
  },
  "clusterConfig": {
    "communicationSpiConfig": {
      "connectTimeout": 2000,
      "messageResponseTimeout": 1000
    }
  }
}
```

## Gerçek parçalama sözleşmesi

Gerçek parçalama, `PARTITIONED` moduna cache başına açık katılım olarak tasarlanır. Önerilen parçalama ayarları cache tanımında `partitioning` altında yer alır. `storeGroup` uygun store’ları seçmeye devam eder. Sürümlü bir yerleşim tablosu her parçanın primary’sini, kopyalarını ve yetki dönemini tanımlar. İlk teslimin hedefi map cache’te tek parçaya yazma ve asenkron anahtarla okumadır. Dağıtık sorgu, otomatik rebalance ve parçalı kuyruk yetkisi ayrı uygulama adımlarıdır.

### Yerleşim ön kontrolü

İlk geliştirme, `PartitioningConfig` ve `Caching.planPartitions` ile gözlenen cluster üyeliğinden bir yerleşim planı üretir. Planlayıcı `storeGroup` ile eşleşen ve kalıcı replikasyon kimliği olan store’ları alır. `REQUIRE_DISTINCT` seçildiğinde her aday store’un belirtilen host veya zone etiketini taşıması ve parça başına yeterli sayıda farklı etiket bulunması gerekir. Plan üretmek cache kaydı açmaz ve yazma yetkisi vermez. Parçalı bir map için `Caching.openPartitionedCache` kullanılır. `createOrGetCache` çağrısı, `partitioning.enabled=true` olan tanımları reddeder.

```java
var requested = new CacheConfig<String>("inventory")
    .setCacheMode(CacheMode.PARTITIONED)
    .setStoreGroup(CacheGroup.attribute("inventory-store", "true"))
    .setPartitioning(new PartitioningConfig().setEnabled(true));
var layout = app.caching().planPartitions(requested);
int partition = layout.partitionOf("item-42");
List<String> owners = layout.owners(partition);
```

`owners` listesinde planlanan primary ilk sıradadır. `builtin-v1` stratejisi yaygın değişmez Java skalerlerini destekler. Özel anahtarlar için `planPartitions(config, keyStrategy)` çağrısına yapılandırmayla aynı sürümlü kimliği taşıyan bir `PartitionKeyStrategy` verilir.

### Kalıcı ilk yerleşim

Gerçek parçalama için yayın ve çözümleme sırasında her katılımcıda aynı `partitioning.layoutAuthorityIdentity` yapılandırılır. Değer, keşifte görünen geçici node ID yerine yetkili düğümün kalıcı cache replikasyon kimliğidir. Yetkili düğümün cache kalıcılığı açık olmalıdır. Ön kontrol tek başına bu ayarı gerektirmez.

```java
requested.getPartitioning().setLayoutAuthorityIdentity(authorityIdentity);

// Yetkili düğümde yerleşimi ilk kez oluştur veya kaydedilmiş sürümü al.
app.caching().publishPartitionPlacement(requested).onComplete(result -> {
    if (result.failed()) app.logger().error(result.cause());
});

// Katılımcı düğümlerde aynı yerleşimi yetkiliden oku.
app.caching().resolvePartitionPlacement(requested).onSuccess(placement -> {
    List<String> committedOwners = placement.partitions().get(partition);
});
```

Yetkili düğüm ilk planı cache adına ayrılmış `.placement.wal` dosyasında sürüm 1 olarak tutar. Üyelik değişikliği tabloyu yeniden hesaplatmaz. Doğrulanmış bir primary devri yeni bir tablo sürümü yayınlar. İstemci cache adını, yetkili kimliği, sürümü, parça ve kopya sayılarını ve anahtar stratejisini doğrular. Yetkiliye ulaşılamazsa veya kayıt yoksa çağrı hata döner. Planlama girdisi yerleşim üretiminde yetkili düğümden alınır. İlk yerleşimdeki store listesi sonradan discovery görünümünden yeniden hesaplanmaz.

Yerleşim tablosu yönlendirme metadatasıdır. Tek başına bir store’a veri yazma yetkisi vermez. Mevcut cache adı için geçiş gereklidir. Yetkili düğümün kalıcı kimliği ve dizini birlikte korunmalıdır. Aynı kimlikle ikinci çalışan düğüm açmayın ve ağ bölünmesinde yetkili kimliğini değiştirerek yeniden yayın yapmayın. İlk yerleşim yanıtı en fazla 1 MiB olabilir ve mevcut `cacheJournalMaxBytes` sınırı saklama için ayrıca geçerlidir.

### Parça WAL’ı ve doğrulanmış primary devri

İlk yerleşim store listesini belirler. Her atanmış store kendi `.partition.wal` dosyasında parça verisini, yazma yetkisi sürümünü, son uygulanan işlem sırasını ve bekleyen teslimatlarını tutar. Parçanın primary’si bir yazımı, artan işlem sıra numarasını ve atanmış her replika için bir outbox kaydını tek WAL işlemine kaydeder. Replika yazımları aynı primary sürümünde sırayla uygular. Sırada boşluk varsa hata döner ve aynı işlem tekrar gelirse yeniden uygulanmaz. Bu ilk profil atanmış store’larda `cachePersistenceDirectory` gerektirir. `cacheJournalMaxBytes` yerel parça dosyası başına uygulanır. Toplam disk kullanımı store’un tuttuğu parça sayısıyla artar.

Eski primary, belirli bir replikaya devir için yazmayı durdurduğunu önce WAL’a kaydeder. Outbox’ta teslimat kaldıysa devir çağrısı hata döner ve eski primary’nin yazma yetkisi kapalı kalır. Hedef, aynı parçanın aynı primary sürümünden gelen işlemleri, eski primary’nin son sıra numarasına kadar kaydettiğini kendi WAL’ında doğrular. Yeni yetki sürümü kalıcı hale geldiğinde yalnız seçilen hedef yazabilir. Ağ bölünmesi yetki devri başlatmaz. Eski düğümün yeniden açılması, WAL’a yazılmış durdurma kararını geri yükler.

Kontrollü devir yetkili düğümde `transferPartitionPrimary(config, partition, currentTerm, targetIdentity)` ile başlatılır. Hedef mevcut bir replika olmalı. Her atanmış store’da önce `preparePartitionStore(config, partition)` çağrısıyla parça WAL’ı hazırlanır. Katılan store’lar devir protokolünü destekleyen sürümü kullanır. Cache başına bir devir ilerler. Yetkili niyeti WAL’a yazar, eski primary’den son sıra numarasını alır ve mevcut replikaların bu sıraya yetiştiğini doğrular. Yeni tablo sürümü ve parçanın yeni yazma yetkisi aynı yerleşim WAL işleminde yayınlanır. Yetkili önce replika olacak store’lara, sonra yeni primary’ye yeni sürümü uygulatır.

Devir bekleyen teslimat hatasıyla kesilirse, bağlantı geri geldikten sonra `retryPendingWrites(partition)` çağrısını başarıyla tamamlayın. Ardından `transferPartitionPrimary` çağrısını aynı parça, eski yetki sürümü ve hedef kimlikle yineleyin. Diğer bağlantı veya zaman aşımı hatalarında aynı devir isteği WAL’daki adımdan devam eder.

Parça eski primary’de durdurulmuşken veya yeni primary henüz yetkiyi kurmamışken `put` ve `getAsync` hata dönen bir `Future` ile tamamlanır. Yerleşim sorgusu, hedefin yerel kurulumu bitmeden yeni tablo sürümünü gösterebilir. Devir tamamlandıktan sonra okuma ve yazmayı yeniden deneyebilirsiniz. Her yeni işlem yetkiliden güncel yerleşimi çözer.

### Anahtar bazlı parçalı veri yolu

İlk tabloyu yetkilide yayınlayın. Her store’da o store’a atanmış parçalar için `preparePartitionStore(config, partition)` çağrısını tamamlayın. Uygulama düğümü `openPartitionedCache(config, valueType)` ile erişim nesnesini açar.

```java
app.caching().openPartitionedCache(requested, String.class)
    .onSuccess(inventory -> inventory.put("item-42", "ready")
        .onSuccess(ignored -> inventory.getAsync("item-42")
            .onSuccess(status -> app.logger().info(status))));
```

`put` anahtarı parçaya yönlendirir. Primary yerel mutasyonu ve atanmış bütün replika teslimatlarını tek WAL işlemine yazar. Başarı, bütün replikaların işlem sırasını kendi WAL’larına kaydedip onaylamasıyla döner. `getAsync` aynı yerleşimden seçilen primary’yi okur ve eksik anahtar için `null` döndürür. Her iki işlem de store’daki primary yetki sürümünü doğrular. Atanmamış store’a veri gönderilmez.

Bir onay alınamazsa yazımın yerel commit’i ve bekleyen teslimatları WAL’da kalır. Sonraki `put` yeni değer yazmadan önce bekleyen teslimatları dener. `retryPendingWrites(partition)` bağlantı geri geldikten veya primary yeniden başladıktan sonra aynı teslimatları açıkça yürütür. Bu ilk sürümde tekrar gönderim talep üzerine çalışır. Zaman aşımı yerel commit sonrasında da gelebilir ve `getAsync` yeni değeri görebilir.

Veri yolu `builtin-v1` skaler anahtarlarını ve çağıranın verdiği Java tipine çözülen JSON değerleri destekler. JSON değer boyutu en fazla 512 KiB, anahtarın metin gösterimi en fazla 16.384 karakterdir. Özel anahtar stratejileri yerleşim planlamasında kullanılabilir. Parçalar arası sorgular ve rebalance ayrı iş adımlarıdır.

### Cache ve cluster ayarları

| Davranış | Taslak seçenek | Önerilen varsayılan ve uygulanma biçimi |
| --- | --- | --- |
| Etkinleştirme | `partitioning.enabled` | `false`. Mevcut `PARTITIONED` tanımları store grubuna tam kopyalar. Mevcut bir cache’i etkinleştirmek veri geçişi gerektirir. |
| İlk yerleşimi yayınlama yetkisi | `layoutAuthorityIdentity` | Varsayılan `null`. Ön kontrol için isteğe bağlı, yerleşimi yayınlamak ve çözümlemek için zorunlu. Tüm katılımcılar aynı kalıcı kimliği kullanır. |
| Mantıksal parça sayısı | `partitionCount` | Yük testi için `256`. Değişiklik anahtarların yeniden yerleştirilmesini gerektirir. |
| Anahtardan parça seçimi | `keyStrategy` | Sürümlü, kararlı yerleşik strateji. Geliştirici kendi stratejisini kaydedebilir. Eşit anahtarların farklı Java serileştirmeleri aynı parça numarasını vermelidir. Strateji değişikliği veri geçişidir. |
| Kopya sayısı | `copiesPerPartition` | Primary dahil `2`. Koordineli yerleşim güncellemesi. |
| Minimum store sayısı | `minStoreNodes` | `copiesPerPartition + 1`, ilk profilde `3`. İlk yerleşim ve yeni plan kabulü için eşik. Bir parçanın yazılabilirliği ayrıca değerlendirilir. |
| Fiziksel kopya ayrılığı | `failureDomainAttribute` ve `failureDomainPolicy` | Varsayılan olarak farklı store kimlikleri. Host veya zone etiketi verilirse `REQUIRE_DISTINCT` varsayılan, `PREFER_DISTINCT` bilinçli tercih. |
| Kalıcılık | `durability` | İlk profil `WAL`. Gelecekte `MEMORY` seçeneği kendi süreç çökmesi sözleşmesiyle eklenebilir. WAL dizinini düğüm düzeyindeki mevcut ayar belirler. |
| Yazım başarısı | `minWriteAcks` | Primary dahil tüm kopyalar. `1 <= minWriteAcks <= copiesPerPartition`. WAL profilinde ACK kalıcı yazım anlamına gelir. Çevrimdışı outbox kaydı bu sayıya dahil edilmez. |
| Yetersiz kopya veya yetki | `writeUnavailablePolicy`, `writeTimeoutMs` | `FAIL_FAST` veya sonlu süreyle `WAIT_UNTIL_DEADLINE`. İlk tercih hızlı hata. Süre aşımında commit öncesi ret ile commit sonrası belirsiz teslimat ayrı durumlar olarak bildirilir. |
| Primary değişimi | `failoverMode` | `VERIFIED_HANDOFF` varsayılan, `MANUAL` seçenek. Quorum tabanlı otomatik yetki seçimi ayrı bir geliştirme. |
| Tekrar deneme | Mevcut outbox limitleri ve önerilen istemci yönlendirme bütçesi | Bir işlem tekrar yönlendirilirse aynı işlem kimliği kullanılır. Tekrar sayısı ve toplam süresi sonludur. |

İki store ve iki kopya, her store’un tüm veri setini tutması anlamına gelir. Üç store ve iki kopya, dengeli yerleşimde her store’un verinin bir kısmını tutmasına izin verir. `minStoreNodes` ilk yerleşim eşiğidir, `minWriteAcks` tek yazımın onay eşiğidir. Primary değişimi için yetki ve son commit ayrıca doğrulanır. Store sayısı düşerse yapılandırılan kopya ve ACK koşulları korunur.

### Önerilen okuma ve işletim ayarları

| Davranış | Taslak seçenek | Önerilen varsayılan ve uygulanma biçimi |
| --- | --- | --- |
| Anahtarla dağıtık okuma | `readPolicy` | `PRIMARY`. Sonraki seçenekler gerekli sürüme yetişmiş replica veya açıkça gecikmeli replica. Mevcut `get(key)` yerel anlamını korur. |
| Sorguda eksik parça | `missingPartitionPolicy` | `FAIL`. Sonraki `PARTIAL` seçeneği, eksik parça kimliklerini açıkça döndürür. |
| Dağıtık sorgu bütçesi | `queryTimeoutMs`, `maxConcurrentShardRequests`, `maxScannedEntries`, `maxPageSize`, `maxResultBytes` | İlk ölçüm profili 2 sn, 4 eşzamanlı istek, sorgu genelinde 50.000 ziyaret ve 1.000 satırlık sayfa. Bayt tavanı ve sayılar yük testiyle kesinleşir. İstek daha düşük bütçe seçebilir. |
| Parçalar arası okuma anı | İlk sürümde tek yerleşim sürümü. İleride ortak veri snapshot’ı seçeneği. | Tek yerleşim sürümündeki yetkili store’lar kullanılır. Veri snapshot’ının tutarlılığı ayrı bir sözleşmedir. |
| Rebalance tetikleme | `rebalanceMode`, `rebalanceDelayMs` | İlk sürüm `MANUAL`. Sonraki `AUTO` modunda kısa üyelik dalgalanmaları için gecikme seçilebilir. |
| Rebalance kaynak sınırı | `maxConcurrentMoves`, `rebalanceBatchBytes`, `rebalanceBytesPerSecond` ve aktarım zaman aşımı | İlk ölçüm profili cache başına bir eşzamanlı taşıma. Batch, hız ve süre normal yazma gecikmesiyle birlikte ölçülür. |
| Eski kopyanın saklanması | `retiredCopyRetentionMs` | Doğrulanmış devirden sonraki saklama süresi. Sayaç, yeni owner son işlem numarasını doğrulayınca başlar. |

Sorgu her parçanın bir yetkili kopyasını işler. Küresel `ORDER BY`, `LIMIT` ve `OFFSET` birleştirilmiş sonuca uygulanır. `COUNT` birer kez alınan parça sayımlarını toplar. Tam `COUNT DISTINCT` parçalar arası tekrarları ayıklayan, bütçeli bir yürütme gerektirir.

### Değişiklik ve uyumluluk kuralları

1. **Veri geçişi.** Parça sayısı, anahtar stratejisi ve mevcut bir cache’te gerçek parçalamayı açma, doğrulanmış veriden yeni yerleşim oluşturmayı gerektirir.
2. **Koordineli yapılandırma.** Store grubu, kopya sayısı, ACK politikası, yetki ve kalıcılık değişiklikleri sürümlü cluster yapılandırmasıyla birlikte uygulanır. Katılımcıların özelliği ve kayıt biçimini desteklediği doğrulanır.
3. **İşletim ve istek limitleri.** Sorgu ve taşıma bütçeleri, canlı değişiklik desteklendiğinde yeni işlemlere uygulanır. Cache veya düğüm tavanı, istek düzeyindeki bütçeyi sınırlar.
4. **Sabit doğruluk kuralları.** Eşit anahtarlar aynı parçaya gider. Her yetki döneminde tek yazma sahibi vardır. Eski dönem yazımları reddedilir. Tekrarlanan teslimat aynı işlemi yeniden uygulamaz. Sorgu her parçayı bir kez sayar.
5. **Yeni sahip ve veri temizliği.** Hedef, parça snapshot’ını ve ardından gelen yazım ve silmeleri son işlem numarasına kadar alır. Yeni yetki ancak doğrulanmış devirden sonra etkinleşir. Eski kopya bu sırada korunur.
6. **Rollout ve geri dönüş.** Mevcut cache’te yazımları duraklatın, outbox’ı boşaltın, WAL yedeğini alın ve doğrulanmış bir kaynak kopyadan yeni yerleşimi hazırlayın. Kopyalar ayrışmışsa kaynak seçiminden önce uzlaştırın. Yeni biçimle kabul edilen yazımlar geri dönüş planına dahil edilir. [Mevcut cluster yükseltme ve WAL geçişi](core-package-migration.md)
