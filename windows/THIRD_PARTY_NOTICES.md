# Windows third-party decoder notices

Quantune for Windows bundles the following Java Sound decoder integrations in its self-contained runtime:

- com.tianscar.javasound:javasound-alac:0.2.3 — Java ALAC decoder, BSD 3-Clause. Project: https://github.com/Tianscar/javasound-alac
- io.github.jseproject:jse-spi-opus:1.1.0 — Java Sound Opus SPI, Xiph.Org variant of the BSD license. Project: https://github.com/jseproject/jse-spi
- The Opus SPI's transitive dependencies include io.github.jseproject:jse-api:1.1.0 (BSD 3-Clause), org.gagravarr:vorbis-java-core:0.8 (Apache 2.0), and com.googlecode.soundlibs:tritonus-share:0.3.7.4 (LGPL 2.1).

These decoders register through Java Sound's service-provider mechanism. Their addition to the package does not replace real-file decoding tests: sample ALAC/Opus playback and Windows-device verification remain outstanding.
