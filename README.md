# Central de Trabalho

Central de Trabalho reúne no Android as conversas e os e-mails que você já acompanha no Teams Web e no Outlook Web do computador. Você recebe avisos, lê o histórico disponível e responde no Teams. No Outlook, você consulta a caixa e abre e-mails para leitura. A sessão do Microsoft 365 continua no navegador do computador.

[English overview](README.en.md) · [Baixar APK e extensão](https://github.com/limaenz/central-app/releases/latest) · [Instalar e parear](docs/INSTALACAO.md) · [Contribuir](CONTRIBUTING.md)

## [Downloads v0.6.1](https://github.com/limaenz/central-app/releases/tag/v0.6.1)

[Android APK](https://github.com/limaenz/central-app/releases/download/v0.6.1/central-app-v0.6.1.apk) · [Chromium / Edge](https://github.com/limaenz/central-app/releases/download/v0.6.1/central-app-v0.6.1-chromium.zip) · [Firefox](https://github.com/limaenz/central-app/releases/download/v0.6.1/central-app-v0.6.1-firefox.zip) · [Ponte](https://github.com/limaenz/central-app/releases/download/v0.6.1/central-app-v0.6.1-bridge.zip) · [Código-fonte](https://github.com/limaenz/central-app/archive/refs/tags/v0.6.1.zip) · [SHA256SUMS](https://github.com/limaenz/central-app/releases/download/v0.6.1/SHA256SUMS)

A lupa do chat pesquisa por autor e texto nas mensagens já carregadas. Use as setas para percorrer os resultados sem perder o contexto. Ao fechar a busca, você volta ao ponto de leitura.

<p>
  <img src="docs/images/chat.png" alt="Conversa no Teams" width="260">
  <img src="docs/images/chat-search.png" alt="Busca no histórico" width="260">
</p>

_Conversa e busca com mensagens fictícias._

## O que funciona

| Recurso | O que aparece no Android |
| --- | --- |
| **Teams** | Conversas identificadas na lista, histórico renderizado e resposta em texto com confirmação do destino |
| **Outlook** | Assunto, remetente, prévia, horário e estado de leitura quando expostos pela interface, além da leitura do corpo sob demanda |
| **Busca e filtros** | Pesquisa nos itens sincronizados, filtros combinados e visões salvas no aparelho |
| **Busca na origem** | Consulta sob demanda no Teams e no Outlook, inclusive com a janela do navegador em segundo plano. No Teams, exibe prévias de Mensagens |
| **T3 Code** | Conversas com os agentes de um servidor que você escolhe, ao vivo, com envio de texto e imagens, aprovações, perguntas e avisos. Liga o celular direto ao servidor, sem o navegador |
| **Serviços** | Escolha entre Teams, Outlook e T3 Code. O que você não usa sai do app e dos avisos |
| **Conexão** | Pareamento com a ponte e HTTPS na rede privada. O app abre desligado, e um botão liga ou desliga tudo |
| **Autorização** | Ligar o app e enviar uma mensagem no Teams pedem a biometria ou o PIN do celular |

O Android guarda uma cópia criptografada da lista do Teams e das mensagens já carregadas. Você pode fechar o app e voltar a ler e pesquisar essas conversas sem rede ou computador. O armazenamento é limitado a 5 MiB. Mensagens inéditas e envios dependem da sessão conectada. Consulte os [limites do histórico local](docs/INSTALACAO.md#uso-diário).

A Central usa os controles e os dados renderizados pelas páginas, sem Microsoft Graph. As listas de conversas e e-mails mostram primeiro as atividades mais recentes. O histórico do Teams vai da mensagem mais antiga à mais recente e abre no fim da conversa. Horários do Outlook que chegam sem fuso aparecem como informados pela caixa. A lista, a conversa e o e-mail abertos se atualizam automaticamente. Confira o horário da última leitura de cada serviço sem alternar filtros. A interface segue o idioma do aparelho e está disponível em português, inglês e espanhol.

## Comece por aqui

1. Baixe no [GitHub Releases](https://github.com/limaenz/central-app/releases/latest) o APK assinado, o ZIP da extensão e o ZIP da ponte da mesma versão. O guia explica como conferir os downloads.
2. No computador com Python 3.11 ou superior, extraia os ZIPs em pastas separadas e carregue a extensão. Na pasta que contém `bridge/`, registre a extensão e inicie a ponte com um comando. Substitua o ID pelo mostrado no navegador.

   - Chrome no Linux — `python3 -m bridge install-host --browser chrome --extension-id ID_DA_EXTENSAO --serve`
   - Edge no Windows — `py -3 -m bridge install-host --browser edge --extension-id ID_DA_EXTENSAO --serve`

3. Abra as abas autenticadas do Teams e do Outlook. No menu da extensão, selecione **Usar esta aba** em cada origem.
4. Pareie pelo convite da rede privada Tailscale ou por HTTPS na rede local. No Android, confirme **Conectado ao computador** e confira o estado das duas origens.

O APK é distribuído pelo GitHub e pode ser instalado diretamente em Android 8 ou superior. O [guia de instalação](docs/INSTALACAO.md) tem os comandos para Linux e Windows, a configuração sem cabo e a solução de problemas.

## Como funciona

```text
Android (Kotlin e Compose)
    │ HTTPS na rede privada
Ponte Python e SQLite no computador
    │ Native Messaging
Extensão do navegador
    │ Interface renderizada
Teams Web e Outlook Web
```

A ponte mantém títulos, prévias, metadados e avisos recentes no computador. O app consulta os detalhes conforme o usuário abre os itens. A cobertura acompanha o recorte que o site renderiza. Consulte a [arquitetura](docs/ARQUITETURA.md) para ver o percurso de cada operação e a [política de segurança](SECURITY.md) para ver o que fica armazenado.

## Compatibilidade

| Componente | Cobertura |
| --- | --- |
| **Android** | Aplicativo nativo para Android 8 ou superior. Consulte as notas de cada release para a cobertura dos testes em aparelho. |
| **Linux** | Instalação da ponte no perfil do usuário. O fluxo integrado de extensão, Native Messaging e API tem cobertura automatizada em Chromium com páginas fictícias. |
| **Windows** | A ponte registra o host para Chrome e Edge no usuário atual. Os testes do IPC e do registro são separados da validação com abas reais. |
| **Navegadores** | O pacote Chromium atende navegadores que suportam a extensão e o Native Messaging. O Firefox tem pacote para instalação temporária. Confirme a versão, as permissões e o comportamento das abas no seu ambiente. |
| **Serviços web** | A cobertura de metadados, busca, histórico e avisos depende da versão da interface, da aba vinculada e da sessão. Uma aba congelada, descartada ou desconectada pode interromper a coleta. |

Em perfis de trabalho, use a Central conforme as permissões da sua organização. A visita a um e-mail ou chat pode atualizar o estado de leitura no serviço. Os [detalhes de uso e diagnóstico](docs/INSTALACAO.md#solução-de-problemas) ajudam a verificar as limitações da sua instalação.

## Projeto aberto

Nenhum servidor, conta ou credencial vem no código. Cada pessoa informa os seus ao parear, e as [opções de configuração](docs/INSTALACAO.md#configuração) cobrem a ponte, o navegador, a rede e a distribuição de uma versão própria.

Consulte as [instruções de desenvolvimento](CONTRIBUTING.md) para compilar o APK, testar os adaptadores com páginas fictícias e enviar uma contribuição. O código fica em [android/](android/), [bridge/](bridge/) e [extension/](extension/). Use [Issues](https://github.com/limaenz/central-app/issues) para bugs e sugestões. Relatos de segurança e privacidade seguem o [canal de divulgação privada](SECURITY.md).

[Histórico de versões](CHANGELOG.md) · [Processo de release](docs/RELEASE.md) · [Código de conduta](CODE_OF_CONDUCT.md) · [Apache License 2.0](LICENSE)
