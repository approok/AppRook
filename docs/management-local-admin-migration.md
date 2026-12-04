# Management yerel yönetici geçişi

Bu geçiş `ManagementApp` dinleyicisini HTTPS ve yerel kullanıcı dosyasına taşır. Uygulama, `approok-auth` çağrısı olmadan HTTP Basic kimlik bilgilerini `user.wli` içindeki PBKDF2 doğrulayıcısıyla kontrol eder.

## Mevcut kurulumu belirle

1. Etkin yönetim yapılandırmasını, servis başlatma komutunu, çalışma dizinini, yönetim URL’sini ve varsa ters vekil yönlendirmelerini kaydet. JSON dosyaları, şablonlar ve ortam değişkenleri üzerinden `managementConfig.authOptions`, `TOKEN`, `Authorization: Bearer`, `http://` ve `endPointConfig.ssl` kullanımını ara. İnceleme çıktısına dosya ve istemci adlarını yaz, kimlik bilgilerini yazma.
2. Management kullanan UI, otomasyon ve sağlık denetimlerini listele. Yönetim dışındaki servislerin `authOptions` veya token kullanımını kendi yapılandırmalarında koru.
3. Geri dönüş için eski sürümün paketini, yönetim yapılandırmasını, eski kimlik bilgisi kaynağını ve ilgili yönlendirmeleri erişimi kısıtlı biçimde sakla. Mevcut bir `user.wli` varsa biçimini doğrula. Eski biçim için yeni sürüme ayrı bir dosya yolu ver.

Depodaki `approok-app/configs/ManagementConfig.json`, `approok-app/resources/configs/management_config.json` ve `approok-test/resources/configs/management_config.json` örneklerinde `managementConfig.authOptions` var ve `endPointConfig.ssl` eksik. `approok-app/configs/ManagementConfigWD.json` TLS ayarlarını içeriyor ve hâlâ `managementConfig.authOptions` taşıyor. Kurulumda servis tarafından yüklenen etkin dosyayı esas al.

## TLS ve hesabı hazırla

1. İstemcilerin kullanacağı DNS adı veya IP ile eşleşen sertifikayı ve sertifika zincirini hazırla. Management yapılandırmasında `endPointConfig.ssl` değerini `true` yap ve `endPointConfig.sslConfiguration` altında JKS veya PKCS12 anahtar deposunun yolunu, türünü ve parolasını sağla. İstemcilerin güven deposuna gerekli CA’yı ekle. Ters vekil varsa istemci ile vekil ve vekil ile Management arasındaki iki bağlantıyı da HTTPS üzerinden doğrula.
2. `managementConfig.userFile` için servis hesabına ait bir dosya seç. Varsayılan yol süreç çalışma dizinine göre `management/user.wli` olduğundan servis çalıştırmalarında mutlak yol kullan. Hesabı ilk başlatmadan önce AppRook çalışma zamanı bağımlılıkları classpath’teyken etkileşimli terminalden oluştur.

   ```text
   java -cp "<AppRook runtime classpath>" com.approok.management.ManagementAdminSetup "<yönetici-kullanıcısı>" "<user.wli mutlak yolu>"
   ```

   Komut parolayı iki kez sorar ve mevcut dosyanın üzerine yazmayı reddeder. Dosyanın servis hesabı tarafından okunabildiğini ve izinlerinin yalnızca sahibine açık olduğunu kontrol et. Dosya baştan eksik bırakılırsa alternatif kurulum yolu HTTPS `<rootPath>/ui/setup/` formudur. Tek kullanımlık kodu servis makinesindeki `user.wli.setup-code` dosyasından al ve kurulumdan sonra formun yeniden hesap oluşturamadığını doğrula.
3. Yeni sürümü ayrı bir TLS portunda veya kısıtlı bir ortamda aç. Yönetim yapılandırmasından eski `managementConfig.authOptions`/TOKEN ayarlarını çıkar. Uygulama yönetim uçlarında Basic kimlik doğrulamasını etkinleştirir.

## İstemcileri geçir ve doğrula

1. API istemcilerinin yönetim taban URL’sinde yeni HTTPS adresini ve `endPointConfig.rootPath` değerini kullan. Management çağrıları için Bearer/TOKEN edinme ve ekleme adımını kaldır, istemcinin HTTP Basic desteğiyle kullanıcı adı ve parolayı güvenli kimlik bilgisi deposundan sağla. `<rootPath>/ui/` girişini yeni hesapla doğrula.
2. Yetkili istemciyle `GET <rootPath>/nodes/list` çağrısının HTTP 200 döndüğünü kontrol et. Kimlik bilgisi olmadan, yanlış parola ve eski Bearer token ile HTTP 401 bekle. Sertifika zinciri ve hostname doğrulamasını açık tut. Düz HTTP üzerinden kimlik bilgisi göndermeden Management URL’sinin kullanılamadığını doğrula.
3. Dizi bekleyen istemcileri `GET <rootPath>/nodes/healthCheck` üzerinde bırak. `observedAt`, `partial` ve `nodes` nesnesini bekleyen istemcileri `GET <rootPath>/nodes/health` yoluna geçir. Bir node yanıt vermediğinde yeni yolda `partial: true` ile birlikte yanıt veren node’ları gör.
4. Yeni örneği yeniden başlat ve aynı hesapla API ile UI erişimini doğrula. Ardından yönetim trafiğini yeni dinleyiciye geçir ve otomasyonların 401/TLS hatalarını izle. Geri dönüş penceresi tamamlandığında eski yönetim token’larını kullanımda oldukları diğer servisleri etkilemeden devre dışı bırak.

## Geri dön

Sertifika doğrulaması, yetkili API/UI erişimi veya kritik otomasyon geçişi başarısızsa yönetim trafiğini yeni dinleyiciden çek. Önceki sürüm ve onun yapılandırmasıyla önceki istemci ayarlarını birlikte geri yükle. Eski kurulum HTTP kullanıyorsa erişimi yönetim ağı veya loopback ile sınırla. Önceki sürümün bir yetkili denetim çağrısını doğrula. Yeni PBKDF2 dosyasını ayrı ve erişimi kısıtlı olarak sakla. Düzeltme sonrasında aynı TLS, hesap ve istemci denetimlerini tekrar çalıştır.
