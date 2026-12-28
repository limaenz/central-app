# Arquitetura

A Central executa o app Android e mantém a ponte e a extensão na máquina em que o usuário tem as abas autenticadas.

```mermaid
flowchart LR
    A["Android<br/>Kotlin e Jetpack Compose"] <-->|HTTPS privado| P["Ponte local<br/>Python e SQLite"]
    A <-->|Leitura local| C["Histórico do Teams<br/>criptografado no aparelho"]
    P <-->|Native Messaging| E["Extensão<br/>com abas vinculadas"]
    E <-->|Interface renderizada| T["Teams Web"]
    E <-->|Interface renderizada| O["Outlook Web"]
    A <-->|HTTPS e WebSocket| V["Servidor T3 Code<br/>escolhido por você"]
```

## Captura e atualização

A extensão observa somente as origens vinculadas no seu menu. Cada adaptação tenta identificar o item a partir dos atributos e controles renderizados nas abas. O host de Native Messaging encaminha esses dados para a ponte. No Linux, o host e o serviço se comunicam por socket Unix do usuário. No Windows, usam IPC em loopback com autenticação do perfil.

A ponte armazena o recorte sincronizado no computador. Ela distingue o horário de observação, o carimbo absoluto e a data com hora sem fuso. Um horário absoluto permite comparar instantes. Um horário do Outlook sem offset mantém o valor apresentado pela caixa. Um campo ainda indisponível pode ficar vazio sem exigir conversão ou estimativa.

Os avisos de uma origem vinculada dependem de um sinal confirmado durante observações contínuas. Vincular uma aba, enriquecer um item, descobrir histórico ou percorrer uma lista antiga atualiza o recorte sem representar uma chegada. O app recupera avisos pelo cursor de eventos e exibe a última leitura de cada origem.

A ponte devolve em `/v1/inbox` uma revisão que também muda quando há alterações sem aviso, como uma prévia atualizada ou a desconexão de uma aba. O Android aguarda em `/v1/changes` com essa revisão. A ponte compara e espera sob o mesmo bloqueio, evitando perder uma alteração entre as duas requisições. A espera termina na primeira mudança ou após 8 segundos em uso e 20 segundos em segundo plano. Em seguida o Android consulta a caixa com o cursor salvo. A troca de rede e o retorno ao app interrompem a espera. Sem revisão, a consulta periódica continua funcionando.

O Android filtra localmente as visões por serviço quando a lista recebida é menor que o limite de 150 itens. Consultas avançadas e buscas continuam usando a paginação da ponte.

Quando a caixa permanece igual, a ponte responde à consulta condicional do Android com HTTP 304. O app reutiliza a resposta anterior para o mesmo cursor. As respostas com novos avisos ficam fora dessa reutilização.

## Histórico offline do Teams

O Android lê o índice local ao iniciar. Ao abrir um chat, consulta primeiro as seis conversas mantidas em memória e, se necessário, lê o arquivo daquela conversa em segundo plano. O app pode exibir a cópia salva enquanto busca mensagens mais recentes. Uma falha de leitura preserva a cópia disponível e o texto de uma prévia fica separado do histórico.

O índice e os históricos são comprimidos e criptografados separadamente, com o pareamento e o vínculo do Teams associados à cópia. O limite de 5 MiB inclui o índice e os arquivos de histórico. Consulte os [limites por conversa e as condições de remoção](INSTALACAO.md#uso-diário).

A disponibilidade da lista indica a última verificação da origem. O chat aberto é revalidado ao entrar e quando a lista muda. Com a extensão compatível, a cada 8 segundos em primeiro plano o Android aproveita a consulta da lista para conferir a última mensagem do painel já aberto. Se o ID continua igual e nenhuma imagem terminou de carregar, a ponte devolve uma lista vazia. A consulta periódica não seleciona outro chat nem ativa a aba.

O serviço de conexão tenta recuperar uma origem vinculada por vez, mesmo em segundo plano. Com um item aberto, prioriza a origem desse item sem impedir a recuperação da outra. Durante envios, suspende as tentativas. A ponte só confirma uma atualização após receber uma nova lista válida para o mesmo vínculo. O processo da extensão verifica a versão do leitor a cada conexão e pode substituir um leitor antigo na mesma página. Uma aba descartada só pode ser recarregada após nova conferência da origem, do ID da aba e do vínculo. O navegador pode exigir ativação temporária de uma aba congelada. A extensão restaura a aba anterior, salvo se o usuário já tiver escolhido outra. A janela não é trazida para a frente.

O leitor descarta as imagens de cartões de links antes de gerar miniaturas. Para leitores antigos, a ponte e o Android omitem imagens sem classificação em mensagens com URL. Para mensagens do Teams, a extensão reduz imagens já renderizadas e legíveis na página a prévias JPEG de até 720 pixels no lado maior. São até quatro por mensagem, 64 mil caracteres Base64 por imagem e 240 mil por resposta, priorizando as mais recentes. Imagens bloqueadas, indisponíveis ou acima do orçamento conservam um marcador. Nenhuma URL ou credencial de mídia é transferida. O cache criptografado inclui as prévias no mesmo limite de 5 MiB.

Ao abrir uma imagem, o Android mostra a prévia local imediatamente. Quando o leitor oferece mais resolução, o visualizador solicita somente a imagem selecionada em `/v1/image`, em faixas de 256 pixels conforme a janela, até 2.048 pixels e 480 mil caracteres Base64. A extensão exige a mesma conversa já aberta, uma mensagem com ID único e uma posição de imagem válida. A imagem maior permanece em memória apenas no visualizador. Os gestos de zoom e arraste funcionam offline com a prévia salva.

## T3 Code

A aba T3 Code é um cliente nativo do protocolo de orquestração v2 do T3 Code. Ela liga o celular diretamente ao servidor escolhido e funciona mesmo com a ponte e o navegador desligados. A Central guarda um único ambiente, o que mantém os ambientes pessoais fora do app.

- **Autorização.** O convite de uso único é trocado por um token limitado a ler e operar conversas. A chave que assina cada pedido (DPoP, ES256) é criada no Android Keystore e não sai do aparelho. O app recusa tokens sem esse vínculo. O token de acesso dura uma hora e é renovado com a mesma chave.
- **Conexão.** Um WebSocket recebe a lista e a conversa aberta como eventos. Depois de uma queda, o app espera intervalos crescentes, reconecta e recebe um recorte novo do servidor, mantendo a tela legível durante a espera. Um comando interrompido é repetido com o mesmo identificador, e o servidor ignora a repetição.
- **Histórico.** A conversa abre pelos turnos recentes. Os anteriores são carregados ao rolar até o topo. Passos recolhidos e saídas longas só são baixados quando você os abre.
- **Imagens.** O app converte cada foto para JPEG de até 2048 pixels no maior lado, o que retira localização e dados da câmera. O arquivo segue para um endereço assinado pelo próprio servidor, enquanto você escreve. As imagens recebidas ficam em um cache de 24 MiB na memória. O app só aceita endereços de arquivo do servidor pareado.
- **Dados locais.** O token e a lista de conversas ficam criptografados com o Keystore, fora do backup. O texto das conversas fica apenas em memória.
- **Segundo plano.** Os avisos usam o mesmo serviço que mantém a Central conectada à ponte. Com a Central desconectada, a aba atualiza ao abrir o app.

O código está em `Work*.kt`: `WorkRpc` cuida do transporte, `WorkAuth` das credenciais, `WorkList` aplica à lista as regras do cliente oficial, `WorkModel` transforma eventos do chat em estado e `WorkClient` coordena a sessão.

## Ações do Android

| Ação | Percurso |
| --- | --- |
| **Pesquisar itens sincronizados** | A ponte filtra os metadados no SQLite e entrega uma página de resultados. Sem conexão, o Android filtra os itens disponíveis no aparelho. |
| **Buscar na aba** | Quando o adaptador anuncia suporte, a ponte solicita a busca pela interface da aba. O resultado é devolvido separadamente, e os itens continuam fechados. O termo chega ao serviço que executa a busca. |
| **Abrir mensagem ou e-mail** | O Teams permite consultar a cópia local. Para obter mais mensagens ou ler um e-mail, a extensão verifica o item na aba vinculada e lê o painel correspondente. |
| **Responder no Teams** | A extensão confere o destino e o compositor. A ponte associa um identificador à tentativa e o app acompanha a confirmação. Se o navegador deixa de confirmar após acionar o envio, o app apresenta a tentativa como incerta. |
| **Conectar e desconectar** | O app inicia ou pausa a consulta HTTPS. Em modo Tailscale, aciona também o cliente oficial instalado no Android. |

O identificador de vínculo permite rejeitar uma ação antiga depois de trocar a aba ou sair da conta, mesmo quando o site reutiliza o identificador do item.

## Onde contribuir

- [android/](../android/) contém a interface nativa, os filtros, o pareamento e o cliente HTTPS.
- [bridge/](../bridge/) contém a API local, o armazenamento, a comunicação com o navegador e a configuração do Tailscale.
- [extension/](../extension/) contém os adaptadores das abas, as permissões e o menu de vínculo.
- [tests/](../tests/) contém a integração com páginas fictícias e os testes da ponte.

Confira [segurança e privacidade](../SECURITY.md) para dados armazenados, retenção e revogação. Veja o [guia de contribuição](../CONTRIBUTING.md) para testar as três partes juntas.
