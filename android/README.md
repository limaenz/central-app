# Central para Android

APK nativo em Kotlin e Jetpack Compose. Requer um Android 8 ou superior. Para compilar, use JDK 17 e o SDK Android com a plataforma 36:

```sh
cd android
./gradlew :app:assembleDebug :app:testDebugUnitTest
```

O APK de desenvolvimento está em `app/build/outputs/apk/debug/app-debug.apk`. A instalação física fica a cargo de quem possui o aparelho e autoriza o pareamento. O modo Tailscale usa o cliente oficial, já configurado no Android. O botão da Central solicita a conexão ou desconexão e a sincronização só começa após a resposta autenticada do Fedora.

A Central aceita HTTPS validado pelo Android. HTTP é restrito a `127.0.0.1` e `localhost` para testes com serviços de loopback. Para rodar em um emulador isolado, use `adb -s <serial-do-emulador> reverse tcp:8787 tcp:8787` e aponte o APK para `http://127.0.0.1:8787` no modo Rede local.

O modo pausado permanece ao reabrir o app. A lista e os rascunhos ficam em memória durante a sessão do APK. A credencial de pareamento e o identificador de uma resposta que ainda aguarda confirmação são protegidos pelo Android Keystore.
