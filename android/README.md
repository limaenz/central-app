# Central para Android

APK nativo em Kotlin e Jetpack Compose. Requer um Android 8 ou superior. Para compilar, use JDK 17 e o SDK Android com a plataforma 36:

```sh
cd android
./gradlew :app:assembleDebug :app:testDebugUnitTest
```

O APK de desenvolvimento está em `app/build/outputs/apk/debug/app-debug.apk`.

Para medir a fluidez no celular, rode `./gradlew :app:assembleOptimized`. O arquivo `app/build/outputs/apk/optimized/app-optimized.apk` usa R8, não habilita o depurador e substitui a instalação de desenvolvimento quando a assinatura coincide. Ele mantém o identificador `.debug` e a chave local de desenvolvimento. A versão de produção é independente. Compare medições feitas na mesma variante e separe a primeira abertura das repetições.

No modo **Tailscale**, conecte o cliente oficial no Android à mesma rede do computador. Na Central, leia o código QR, cole o convite ou preencha o endereço e o código manualmente. Se já houver um computador pareado, abra **Configurações → Trocar conexão**. A Central só substitui esse vínculo após validar a credencial nova em uma consulta autenticada.

Os botões **Conectar** e **Desconectar** também controlam o cliente oficial do Tailscale. A leitura do QR roda no aparelho e pede acesso à câmera quando acionada. [ZXing Android Embedded](https://github.com/journeyapps/zxing-android-embedded/tree/v4.3.0) · [ZXing Core](https://github.com/zxing/zxing/tree/zxing-3.4.1/core)

A Central aceita HTTPS validado pelo Android. HTTP é restrito a `127.0.0.1` e `localhost` para testes com serviços de loopback. Para rodar em um emulador isolado, use `adb -s <serial-do-emulador> reverse tcp:8787 tcp:8787` e aponte o APK para `http://127.0.0.1:8787` no modo Rede local.

O campo de busca da lista pesquisa os itens sincronizados. Use **Buscar na aba** para consultar mensagens no Teams ou e-mails no Outlook pelo navegador do computador. A busca exibe prévias dos resultados que a aba renderiza. Se a aba estiver suspensa, a opção aparece quando a ponte confirma a disponibilidade da busca e a identidade vinculada.

Use a seta circular para pedir uma nova leitura das abas pelo computador. Com **Todos** selecionado, a Central tenta atualizar Teams e Outlook. Com uma origem selecionada, atualiza aquela aba.

O modo pausado permanece ao reabrir o app. A lista e os rascunhos ficam em memória durante a sessão do APK. A credencial de pareamento e o identificador de uma resposta que ainda aguarda confirmação são protegidos pelo Android Keystore.
