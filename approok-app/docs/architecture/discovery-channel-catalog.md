# Discovery iletişim kataloğu

Aktif HTTP Discovery düğümü, belgelenmiş HTTP/HTTPS rotalarını, EventBus consumer’larını, TCP işleyicilerini ve kuyruk iş tiplerini aynı ekranda gösterir. Özellik varsayılan olarak kapalıdır.

[Örnek yapılandırma](../../configs/DiscoveryDocs.json) ile `examples.EventBusByConfigApp` uygulamasını `approok-app` dizininden `-c --f configs/DiscoveryDocs.json` argümanlarıyla başlatın. Tarayıcıdan `http://127.0.0.1:8381/dsc/docs/` adresini açın. **Tüm küme** ve **Yerel düğüm** canlı kayıtlardan beslenir. **Örnekler** dört fatura işlemiyle ekranı gezmenizi sağlar.

## Yayın ayarları

`clusterConfig.discoverySpiConfig.documentation` dalında `enabled` yayın anahtarıdır. `listener: "discovery"` mevcut Discovery dinleyicisini kullanır. `path` bu dinleyicinin `rootPath` değerine eklenir. Varsayılan yol `/docs` olur. Ayrı bir uygulama endpoint’i açmak gerekmez.

HTML, JavaScript, CSS, örnekler ve API aynı erişim kuralından geçer. `access.mode: "loopback"` için istemci adresi ve istek hedefi yerel olmalıdır. Dinleyicinin TLS, ağ erişimi ve HTTP istek kısıtları da geçerlidir. Ağ üzerinden yayın için Discovery dinleyicisinde HTTPS ve kimlik doğrulama açılır. Katalogda `access: {"requiredAuthority":"role:docs-reader"}` seçilir. HTTP dinleyicisinde bu ayar kullanılırsa Discovery çalışmaya devam eder ve katalog yapılandırma hatasını günlüğe yazar. TOKEN kipinde istemci ya da önündeki kimlik doğrulama vekili her isteğe yetkilendirme başlığını ekler. BASIC kipi uygulamada yapılandırılmış bir Basic sağlayıcısı gerektirir.

OAuth Resource Server yapılandırılmış dinleyicilerde katalog bu sürümde kapalı kalır.

İsteğe bağlı `gatewaySwaggerUrl` ve `gatewayOpenApiUrl` alanları Gateway’in kullanıcıların erişebildiği tam HTTP(S) adresleridir. HTTP/HTTPS belgelerinden ilgili Gateway belgelerine geçiş sağlarlar. Gateway’de OpenAPI ve Swagger UI yayını kendi ayarlarıyla açılır.

## Belge API’si

| Okuma işlemi | Sonuç |
| --- | --- |
| `GET api/v1/channels` | Özetler, toplam kayıt sayısı, kaynak düğümler ve belgesi alınamayan düğümler |
| `GET api/v1/channel?id=…&variant=…` | Seçilen sürümün girdisi, yanıtları, hata eşlemeleri, şemaları ve tanımlanmış örnek gövdeleri |

Her iki adres de katalog köküne görelidir. `scope=local` ve `scope=cluster` yerel ve küme kapsamını seçer. Liste isteği `q`, virgülle ayrılmış `protocol`, `offset` ve `limit` alır. Varsayılan sayfa boyutu 100, üst sınır 250 kayıttır.

Şemayı, Java tipini bilen kaynak düğüm üretir. Desteklenmeyen tiplerde tip adı ve şemanın kullanılamadığı bilgisi gösterilir. Örnek gövdeler belgedeki kodlanmış biçimleriyle taşınır.

Aktif Discovery, güncel üye bağlantılarından sürümlü görüntüleri iki saniyelik aralıklarla ister. Bir seferde en fazla 16 istek gönderir. Kaynak süreç ve revizyon aynıysa üye yalnızca sürüm bilgisini döndürür. Bağlantı değiştiğinde yeni görüntü alınır. Ayrılan üyeler listeden çıkar. Aynı hizmet, protokol, işlem ve adresteki eşdeğer belgeler kaynaklarıyla birleştirilir. Farklı sözleşmeler ayrı sürümler halinde görünür. Tarayıcı açıkken canlı liste on saniyede bir yenilenir.

Belge kayıtları aynı kaldığı sürece düğüm önceki şemaları ve görüntüyü kullanır. Şema üretimi, uzak belge çözümleme ve sorgu sonuçlarını JSON olarak hazırlama her düğümde tek bir katalog iş parçacığı üzerinde yürür. Sekiz iş kuyrukta bekleyebilir. Kuyruk doluysa HTTP API, `503` ve `Retry-After` başlığı döndürür. Discovery trafiği kendi dinleyicisinde devam eder.

Uzak düğümün tüm belge yanıtı, TCP zarfı ve sonlandırıcı dahil en fazla 1 MiB olabilir. Bu sınır aşılırsa kaynak düğüm isteğe hata döndürür ve küme listesi o düğümü belgesi alınamayanlar arasında gösterir. Yerel belge API’sinde bu TCP sınırı uygulanmaz.

Kaynak düğüm aynı anda en fazla dört TCP katalog yanıtı hazırlayıp gönderebilir. Bir bağlantıda önceki yazım bitene kadar yeni belge yanıtı hazırlanmaz. Yazım tamamlandığında veya bağlantı kapandığında yer açılır. Bağlantı yeni veri kabul edemediğinde Discovery sonraki sorgu turunda yeniden dener.
