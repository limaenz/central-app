# Histórico de versões

## [0.6.2](https://github.com/limaenz/central-app/releases/tag/v0.6.2) — 2026-12-28

- A extensão continua sincronizando as prévias do Teams quando uma sobreposição oculta a lista para a acessibilidade e as conversas continuam renderizadas.
- A extensão pode retornar à área Chat quando a aba vinculada está em segundo plano e o controle de navegação está disponível. A leitura da lista por trás da sobreposição não habilita comandos de interação nela.

## [0.6.1](https://github.com/limaenz/central-app/releases/tag/v0.6.1) — 2026-12-28

- O chat do Teams abre a partir da mensagem mais recente. O cabeçalho, o campo de resposta e as primeiras mensagens aparecem em etapas para reduzir o trabalho de cada quadro.
- Durante a transição, o Android deixa de desenhar a caixa assim que ela fica coberta. O leitor reaproveita os formatos de data e hora da lista.
- O Outlook evita piscar o indicador de carregamento quando o corpo do e-mail chega rapidamente.
- A caixa prepara algumas linhas próximas da área visível e anima a prévia apenas quando o conteúdo muda.

## [0.6.0](https://github.com/limaenz/central-app/releases/tag/v0.6.0) — 2026-12-28

- A ponte tem ZIP próprio para Linux e Windows. O comando `install-host --serve` registra o navegador e inicia a ponte local.
- O comando `revoke-all` invalida também os convites pendentes, mesmo quando nenhum aparelho está pareado.

- A Central mantém a lista e a barra inferior no lugar ao abrir uma conversa ou um e-mail. A volta reaproveita a lista, e uma conferência rápida do histórico salvo deixa as mensagens na mesma posição.
- A prévia atualizada aparece com uma transição curta. A lista dispensa uma segunda consulta nos filtros por serviço quando a caixa já está completa.
- A lista recebe novas prévias sem precisar alternar entre abas ou filtros. O chat e o e-mail abertos acompanham novas mensagens e mostram o horário da última leitura.
- A Central tenta restabelecer a conexão mais cedo, inclusive quando o computador ficou com o navegador em primeiro plano.
- A ponte avisa o Android assim que recebe mudanças do Teams ou do Outlook, inclusive com a Central em segundo plano. A lista mostra a hora da última leitura de cada origem.
- O Outlook reconhece respostas mais recentes na mesma conversa e novas entradas no topo que compartilham o minuto da anterior.
- Ao ficar em segundo plano, a Caixa de Entrada do Outlook retoma o topo mesmo quando o navegador restaurou a posição de uma leitura antiga.
- O Teams reconhece a troca do botão de envio ao preencher o texto e confirma novamente a conversa antes de enviar.
- A extensão volta a vincular sozinha as abas do Teams e do Outlook quando o navegador ou o computador reinicia. Antes, era preciso abrir o menu da extensão em cada aba. A escolha de pausar também passa a valer após o reinício.
- Abrir conversas e e-mails ficou rápido mesmo com o navegador em segundo plano. Antes, o navegador atrasava a leitura até o tempo se esgotar, ou congelava a aba.
- A lista do Outlook traz cerca de 40 e-mails, em vez dos 7 ou 8 visíveis na tela, e retira os que foram apagados ou movidos. O nome da pasta não traz mais ícones nem contadores.
- E-mails com etiqueta mostram remetente e assunto separados. Imagens enviadas no corpo aparecem no app, e um e-mail feito só de imagem externa explica isso, em vez de mostrar erro.
- As conversas do Teams mostram autor, prévia, horário, pasta e estado de não lida. Mensagens novas geram aviso também nas conversas que não estão abertas no computador, exceto nas silenciadas.
- A extensão se recarrega sozinha quando seus arquivos são trocados por outra versão.
- Uma conversa sem prévia mostra os ícones na linha do nome.

## [0.5.0](https://github.com/limaenz/central-app/releases/tag/v0.5.0) — 2026-12-22

### T3 Code nativo

- Nova aba **Code**, um cliente do T3 Code feito em Kotlin e Compose, para acompanhar os agentes do servidor que você escolher. O celular conversa direto com o servidor T3 escolhido, sem passar pela ponte ou pelo navegador do computador.
- Lista com as mesmas seções, ordem, estados e contagens do T3 Code oficial, incluindo agentes que aguardam tarefas em segundo plano. Cada linha mostra projeto, modelo, conta, pull request e tempo.
- Busca por título, projeto ou número do pull request, e filtro por projeto. O chat mostra a resposta ao vivo, os passos, os planos e os arquivos alterados. Você pode enviar, enfileirar, intervir, parar, aprovar comandos, responder perguntas, trocar modelo e acesso, fixar, arquivar e iniciar conversas.
- A conexão volta sozinha após queda de rede ou reinício do servidor. Uma mensagem enviada sem conexão segue quando o servidor responde, sem repetição.
- Avisos por conversa quando um agente termina, falha ou precisa de você.
- Envie até oito imagens por mensagem, com ou sem texto, e abra em tela cheia as imagens da conversa. O app reduz a foto e retira localização e dados da câmera antes do envio.

### Teams e Outlook

- Imagens enviadas no Teams aparecem no chat e abrem em tela cheia com zoom. As artes de prévia dos links ficam de fora.
- O app tenta recuperar sozinho uma aba suspensa ou um leitor antigo, sem exigir que você recarregue a página.
- Os avisos de novos e-mails também aceitam a Caixa de Entrada do Outlook em inglês e espanhol.
- Tocar em um aviso volta à tela aberta. Antes, o Android criava uma segunda cópia da tela.

### Central mais simples

- A tela principal mostra só o título, os filtros e as conversas. Um ponto ao lado do título indica a conexão, e um cartão aparece apenas quando algo precisa de você.
- Cada conversa ocupa duas linhas, com avatar, horário curto e uma linha de prévia. Chats têm avatar redondo e e-mails têm avatar quadrado. Nos e-mails, o remetente vem antes do assunto.
- Itens não lidos ficam em negrito, com um ponto. Um filtro rápido mostra só os não lidos.
- A lupa abre a busca, que também oferece **Buscar na aba**. O botão ao lado dos filtros rápidos reúne período, remetente, pasta e visões salvas, e ganha um ponto quando há filtro ativo.
- Conversas e e-mails seguem uma só ordem, do mais novo ao mais antigo, em qualquer filtro. Antes, os e-mails sem fuso horário ficavam agrupados por pasta, depois das conversas.
- O estado de cada serviço, a última sincronização e o botão de desconectar ficam em **Configurações**, no menu do topo.

### Ligar e desligar

- A Central abre desligada, inclusive depois de reiniciar o celular ou atualizar o app. Desligada, ela não conecta, não mantém serviço em execução e não envia avisos. Isso inclui o T3 Code.
- Um botão central liga tudo de uma vez: Tailscale, Teams, Outlook e T3 Code. O anel em volta tem um trecho para cada serviço e se completa conforme eles respondem.
- Ligar exige a biometria ou o PIN do celular. Sem bloqueio de tela configurado, a Central não liga.
- O botão de energia no topo das duas abas leva ao mesmo controle para desligar. O aviso de conexão também tem **Desconectar**.
- O app se abre a partir do botão e volta para dentro dele.
- Se o Android encerrar o app com a conexão ligada, ela volta sozinha. A tela pede autenticação antes de mostrar o conteúdo.

### Envio no Teams

- Cada mensagem do Teams pede autorização antes de sair. O Android mostra o destinatário e o texto, e o envio só acontece depois da biometria ou do PIN.

### Gestos, movimento e desempenho

- O app tem duas abas: **Central** e **Code**. Na Central, **Todos**, **Teams** e **Outlook** filtram a mesma lista.
- O gesto de voltar acompanha o dedo e mostra a lista atrás da conversa. Solte no meio para desistir.
- Puxe a lista para baixo para atualizar o Teams e o Outlook. Sem conexão, o mesmo gesto tenta reconectar.
- Abrir e fechar uma conversa tem uma transição curta. Itens que chegam deslizam até o lugar. O resultado de um filtro aparece na hora, com um esmaecer breve.
- Ao abrir o app, as conversas entram em sequência, uma única vez. A lista se dissolve no preto das bordas, a marca da aba desliza até a escolhida e a linha tocada afunda de leve.
- Um esboço das linhas ocupa o lugar do indicador giratório no primeiro carregamento. O celular vibra de leve quando o Teams confirma ou recusa um envio.
- Os efeitos respeitam a opção do Android que remove animações.
- O APK ficou 24% menor, sem idiomas e recursos que o app não usa. Com o perfil de compilação incluído, a abertura medida em um Galaxy S25 FE passou de cerca de 170 ms para 140 ms.
- Os indicadores de agente em trabalho avançam dez vezes por segundo, em vez de acompanhar a taxa da tela. Com um agente ativo na lista, o uso de processador medido em um Galaxy S25 FE caiu de 54% para 17% de um núcleo.
- Voltar de uma conversa do T3 Code mantém a busca, o projeto escolhido e as seções abertas.

### Segurança e continuidade

- **Exigir desbloqueio**, em **Configurações**, pede biometria ou PIN ao abrir o app e depois de um minuto fora dele. A opção também oculta o conteúdo na tela de recentes. Vem desligada.
- A cópia de dados entre aparelhos deixa de fora todos os arquivos da Central.
- O app tenta reconectar assim que a rede volta, sem esperar o próximo intervalo.
- Com a ponte parada, o cartão de conexão informa isso, em vez de citar uma ação recusada.

### Configuração

- Em **Configurações**, escolha quais serviços usar entre Teams, Outlook e T3 Code. Um serviço oculto sai do app e dos avisos, sem perder o pareamento.
- Quem só usa o T3 Code abre o app direto nessa aba.
- O menu da extensão aparece em português, inglês ou espanhol, conforme o navegador.
- Quem distribui uma versão própria pode definir o identificador e o certificado do APK sem alterar o código. O [guia de instalação](docs/INSTALACAO.md#configuração) reúne todas as opções.
- Os testes procuram credenciais e dados pessoais nos arquivos do repositório.

## [0.4.0](https://github.com/limaenz/central-app/releases/tag/v0.4.0) — 2026-12-21

### Histórico offline do Teams

- O Android restaura a lista de conversas e as mensagens salvas ao reabrir a Central. A leitura e a busca dentro do chat funcionam sem rede. A tela identifica a última cópia sincronizada ou mostra a prévia da caixa quando ainda não há histórico.
- O app comprime e criptografa os dados com uma chave do Android Keystore. A cópia local ocupa até 5 MiB, com até 200 itens na lista, 64 históricos e 160 mensagens por conversa. Desconectar preserva os dados. Remover o pareamento apaga a cópia.
- O app tenta recuperar leituras interrompidas e atualiza o chat aberto quando a conexão retorna. A ponte evita transferir a caixa inteira quando nada mudou. As consultas em segundo plano são menos frequentes.

### Correções de sincronização

- A extensão aguarda o carregamento do painel e verifica a conversa durante a troca de chat. Uma única mensagem representada por elementos aninhados deixa de ser descartada como duplicada.
- A leitura recupera linhas de conversas que saíram da área visível e pode restabelecer a comunicação com a aba sem ativá-la. A recuperação não repete envios.
- A sincronização acompanha mudanças contínuas na página e atualiza prévias mesmo quando o Teams não informa o horário. A leitura de mensagens inéditas e o envio ainda precisam da ponte e da sessão autenticada.

## 0.3.0 — 2026-12-21

- Conversas do Teams com balões escuros, horários, separadores por dia e agrupamento por autor. A seta flutuante volta às mensagens recentes.
- A busca no chat destaca o resultado no histórico carregado. Use as setas para navegar entre as ocorrências. Fechar a busca restaura a posição de leitura.
- A confirmação de envio preserva o rascunho editado enquanto a resposta estava pendente. O botão mostra o andamento e a confirmação do Teams.
- A caixa de entrada mantém a paginação ao voltar de uma conversa. Há um atalho para itens não lidos e um painel compacto quando as duas origens estão prontas.
- Atualização do ícone, do pareamento e do menu da extensão com o tema Vantablack. O APK de distribuição usa otimização R8.

## 0.2.1 — 2026-12-21

- O histórico do Teams abre na última mensagem. As mensagens aparecem da mais antiga à mais recente, com a opção de carregar mensagens anteriores no topo.
- As listas de conversas e e-mails continuam da atividade mais recente à mais antiga.

## 0.2.0 — Pré-lançamento

- Lista por recência com datas confirmadas, remetente, assunto e prévia do Outlook, além do histórico paginado do Teams.
- Busca local por trecho e sem distinção de acentos, filtros combinados e visões salvas. Busca sob demanda nas abas autenticadas do Teams e do Outlook, inclusive com a janela do navegador em segundo plano. O Teams retorna prévias da seção Mensagens.
- Atualização manual da origem selecionada ou das duas abas quando **Todas** estiver selecionado.
- Monitoramento da atualização por origem e avisos vinculados ao item com chegada confirmada. Descobertas de histórico e enriquecimento de metadados ficam fora dos avisos de chegada.
- Pareamento por QR Code, ajustes na configuração do Tailscale, suporte experimental à ponte no Windows e interface Android em português, inglês e espanhol com tema Vantablack.

## 0.1.0 — Pré-lançamento

- Central nativa para Android com filtros de origem, histórico e respostas no Teams, leitura do Outlook e notificações.
- Pausa persistente no Android, controle de conexão via cliente Tailscale já configurado e recuperação dos eventos recentes observados pela ponte.
- Ponte local Linux com pareamento de uso único, API privada, Native Messaging e proteção contra reenvio da mesma resposta.
- Extensão Chromium e variante para instalação temporária no Firefox.
- Testes da ponte, do APK e dos adaptadores com páginas fictícias. A integração Chromium usa o host Native Messaging e a API local.

A compatibilidade com as interfaces de trabalho, o histórico disponível e a entrega das notificações variam conforme o navegador, a sessão e o aparelho. Consulte a [compatibilidade](README.md#compatibilidade).
