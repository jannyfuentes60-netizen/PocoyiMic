# PocoyiMic 🎤

Reproduce tus rolas, baits y sonidos directo en el micrófono del juego:
Roblox, Discord, WhatsApp o la app que elijas. Tu voz se sigue
escuchando mezclada con la rola.

- **Sin root y sin PC**: usa [Shizuku](https://shizuku.rikka.app/)
  (se inicia con depuración inalámbrica desde el mismo celular).
- **Liquid glass de Mornye**, el mismo de PocoyiTUBE Music
  (`liquid_glass_widgets`).
- Importa cualquier audio de tus archivos (mp3, m4a, ogg, wav, flac…).
- Volumen de tu voz y de la rola por separado, repetir, burbuja
  flotante encima del juego.

## Cómo se usa

1. Instala Shizuku y pícale «Iniciar vía depuración inalámbrica».
2. Abre PocoyiMic, dale permiso en Shizuku e importa tus sonidos.
3. Elige la app (Roblox por defecto) y pícale **Iniciar**.
4. Entra al juego, apaga y enciende tu micrófono una vez, y pica un sonido.

Ojo: Shizuku se tiene que volver a iniciar cada que reinicias el celular.
La música se escucha como chat de voz (mono y comprimida), no en alta
fidelidad.

## Créditos

El motor de micrófono virtual usa el código abierto de
[VirtuMic](https://github.com/IndiTheo/VirtuMic) (licencia MIT, incluida
en `android/app/src/main/assets/VIRTUMIC-LICENSE.txt`), corriendo como
usuario shell vía Shizuku para registrar la política de audio loopback.
