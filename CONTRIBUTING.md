# Como contribuir

Comece com uma [issue](https://github.com/limaenz/central-app/issues) que descreva o problema ou a mudança de comportamento. Para falhas, informe o componente, a versão do Android ou do navegador, os passos para reproduzir e os resultados observado e esperado. Use uma página fictícia ou um relato sem identificação.

Vulnerabilidades e falhas de privacidade devem seguir a [política de segurança](SECURITY.md).

## Ambiente local

- Linux e Python 3.11 ou superior para a ponte. A ponte usa apenas a biblioteca padrão.
- Node.js 24 e Chromium do Playwright para testar a extensão.
- JDK 17, SDK Android com a plataforma 36 e ferramentas de compilação para o APK.

Na raiz do repositório:

```sh
python3 -m unittest discover -s tests -v
(cd extension && npm ci && npx playwright install chromium && npm test)
PLAYWRIGHT_MODULE="$PWD/extension/node_modules/playwright" node tests/browser_integration.cjs
(cd android && ./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug)
```

Em um Linux sem as bibliotecas do navegador, use `npx playwright install --with-deps chromium` na pasta `extension/`. O teste integrado cria um perfil descartável do Chromium e usa páginas fictícias no loopback.

## Pull requests

Mantenha a mudança focada e descreva como ela foi verificada. Para mudanças nos adaptadores web, inclua uma página fictícia ou amplie uma fixture existente. Preserve a verificação do destino no Teams, a leitura exclusiva no Outlook e a recuperação de envios sem duplicá-los. Descreva separadamente a verificação com páginas fictícias e qualquer teste que tenha sido realizado com autorização em um navegador real.

Contribuições são aceitas sob a [Apache License 2.0](LICENSE).
