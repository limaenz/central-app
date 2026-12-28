# Extensão da Central de Trabalho

Conecta abas selecionadas do Teams Web e do Outlook Web ao serviço local no Linux ou Windows. Opera sobre controles e dados renderizados pela página. O Outlook oferece leitura. O Teams oferece histórico e envio de texto com destino confirmado. O navegador e o perfil de trabalho precisam permitir a extensão.

## Instalar

1. No Chromium, abra a página interna `chrome://extensions`, ative o modo do desenvolvedor e use **Carregar sem compactação** na pasta `extension/`. Expanda **Identificação para instalação** no menu da extensão para obter o ID. O instalador da ponte registra `com.central_trabalho.bridge` com esse ID. Mantenha o diretório da extensão estável para preservar o ID.
2. No Firefox, gere a variante com `node extension/build-package.mjs firefox /tmp/central-trabalho-firefox`. Use **Load Temporary Add-on** em `about:debugging#/runtime/this-firefox` e selecione o `manifest.json` gerado. O ID fixo para registrar com a ponte é `central-trabalho@local`. A instalação temporária termina quando o Firefox fecha. A variante é gerada com o esquema do Firefox e precisa ser verificada no aparelho de uso.
3. Inicie o serviço local e, na aba de cada produto, abra a extensão e pressione **Usar esta aba**. Conceda apenas a permissão solicitada para aquela origem. Ao reiniciar o navegador, a extensão reencontra sozinha a aba de cada site permitido. Se houver duas abas do mesmo produto, escolha uma pelo menu. **Pausar extensão** interrompe a leitura e o envio no navegador, independentemente do botão de pausa no Android, e continua valendo após reiniciar.

Os comandos do serviço ficam no [guia de instalação](../docs/INSTALACAO.md). Para os requisitos do navegador, consulte [Native Messaging](https://developer.mozilla.org/en-US/docs/Mozilla/Add-ons/WebExtensions/Native_messaging).

## Comportamento

- A extensão coleta itens visíveis com identificadores verificáveis. Com a aba do Outlook em segundo plano, ela percorre a lista e reúne cerca de 40 e-mails, e depois volta ao topo. Um e-mail que saiu desse trecho da pasta também sai da Central. Um chat fora da lista renderizada pode ficar indisponível temporariamente. O histórico depende dos itens que o Teams Web renderiza ao navegar na conversa. A abertura de um e-mail pode marcá-lo como lido, conforme as preferências do Outlook.
- Assunto, remetente, prévia e estado de leitura entram quando a linha do Outlook os expõe separadamente. Horários sem fuso ficam como data e hora exibidas na caixa. Na Caixa de Entrada em português, inglês ou espanhol, a visão padrão **Tudo** permite avisos para novos itens não lidos com horário posterior ao que já foi observado. Visões com filtros diferentes ou desconhecidos oferecem leitura e busca.
- A coleta normal lê a lista renderizada em abas abertas, inclusive em segundo plano. **Atualizar** solicita uma nova leitura da origem selecionada ou das duas abas. Enquanto a aba está vinculada, a extensão mantém um bloqueio que evita o congelamento e pede ao navegador que não a descarregue. Pausar desfaz os dois. Se o navegador congelar uma aba mesmo assim, a extensão pode selecioná-la temporariamente para retomar a leitura, preservando a janela em primeiro plano. A Central exibe o estado e a última sincronização de cada origem.
- A busca sob demanda usa os controles verificados do Teams e do Outlook. No Teams, retorna prévias da seção **Mensagens**. Após a consulta a extensão volta à vista anterior quando consegue confirmá-la. As prévias ficam na resposta da busca. Nenhum resultado é aberto automaticamente.
- A aba selecionada pode navegar para o chat ou e-mail solicitado. Use abas dedicadas para reduzir conflitos com o uso simultâneo no computador. Um envio com destino ambíguo ou compositor já preenchido é recusado. Depois de acionar **Enviar**, a extensão só confirma quando observa uma nova mensagem enviada, com horário recente e texto coincidente, dentro da conversa confirmada.
- Controles em versões diferentes dos sites podem usar outra marcação. Valide a compatibilidade com o seu navegador antes de usar dados reais. A extensão desativa uma operação que não consegue identificar. As páginas fictícias validam os controles conhecidos sem autenticar no Teams ou Outlook.

## Testes

```sh
cd extension
npm ci
npx playwright install chromium
npm test
```

Se já houver um executável Chromium para teste, use `CENTRAL_TEST_CHROMIUM=/caminho/chrome npm test`. Para rodar apenas as validações de protocolo, use `npm run test:contract`.

Para testar a extensão empacotada com páginas fictícias, gere uma pasta nova com `node extension/build-package.mjs chromium /tmp/central-trabalho-fixture --fixture` e sirva os arquivos localmente:

```sh
python3 -m http.server 8766 --bind 127.0.0.1 -d extension/fixtures
```

Use `http://127.0.0.1:8766/teams.html` e `http://127.0.0.1:8766/outlook.html`. A variante padrão só reconhece as origens HTTPS do Teams e do Outlook; a variante de teste aceita apenas os dois caminhos locais e porta acima quando o usuário seleciona a aba.
