# MyDebug Port Killer

IntelliJ IDEA eklentisi: hangi portu hangi sürecin dinlediğini gösterir ve IDE'den çıkmadan süreci öldürür.

"Address already in use" anları için: kapanmamış bir sunucu, portunu bırakmamış bir debug oturumu.

[English](README.md)

VS Code için de var: aynı panel eklenti olarak [`vscode/`](vscode/README.md) klasöründe.

## Ne yapar

- **Port Killer** araç penceresi (altta): dinleyen bütün TCP portları; adres, PID, süreç adı ve komut satırı.
- Port, PID, süreç adı ya da komut satırının herhangi bir parçasıyla arama.
- Seçili süreçleri araç çubuğundan, `Delete` tuşuyla ya da sağ tık menüsünden öldürme. Onay sormadan hiçbir şey
  öldürülmez; IDE'nin kendisi ve işletim sistemi süreci reddedilir.
- **Tools | Kill Process on Port…**: port numarasını yazın, orada kim dinliyorsa görün ve portu boşaltın.
- `F5` listeyi yeniler.

## Nasıl çalışır

Eklenti işletim sisteminin kendi araçlarını kullanır; makinenizden dışarı hiçbir şey çıkmaz.

| Sistem | Portlar | Öldürme |
|---|---|---|
| Windows | `netstat -ano`, adlar JVM ve `tasklist` üzerinden, komut satırları tek CIM sorgusuyla | JVM'in `destroyForcibly` çağrısı, olmazsa `taskkill /F` |
| macOS, Linux | `lsof -nP -iTCP -sTCP:LISTEN`, `lsof` yoksa `ss -ltnp` | JVM'in `destroyForcibly` çağrısı, olmazsa `kill -9` |

Başka bir kullanıcının süreci ya da bir sistem hizmeti, ancak IDE yeterli yetkiyle (Windows'ta yönetici olarak)
çalışıyorsa öldürülebilir.

## Derleme

    ./gradlew buildPlugin     # build/distributions/portkiller-<sürüm>.zip
    ./gradlew verifyPlugin    # en eski desteklenen ve yerel IDE'ye karşı Plugin Verifier

Derlemek için JDK 25 gerekir (2026.2 platformu); eklenti IntelliJ IDEA 2025.1 ve sonrasında çalışır.

Kurulum: *Settings | Plugins | ⚙ | Install Plugin from Disk…* ile zip dosyasını seçin.

## Lisans

Apache-2.0
