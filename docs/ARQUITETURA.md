# Arquitetura

A Central executa o app Android e mantém a ponte e a extensão na máquina em que o usuário tem as abas autenticadas.

```mermaid
flowchart LR
    A["Android<br/>Kotlin e Jetpack Compose"] <-->|HTTPS privado| P["Ponte local<br/>Python e SQLite"]
    A <-->|Leitura local| C["Histórico do Teams<br/>criptografado no aparelho"]
    P <-->|Native Messaging| E["Extensão<br/>com abas vinculadas"]
    E <-->|Interface renderizada| T["Teams Web"]
    E <-->|Interface renderizada| O["Outlook Web"]
```

## Captura e atualização

A extensão observa somente as origens vinculadas no seu menu. Cada adaptação tenta identificar o item a partir dos atributos e controles renderizados nas abas. O host de Native Messaging encaminha esses dados para a ponte. No Linux, o host e o serviço se comunicam por socket Unix do usuário. No Windows, usam IPC em loopback com autenticação do perfil.

A ponte armazena o recorte sincronizado no computador. Ela distingue o horário de observação, o carimbo absoluto e a data com hora sem fuso. Um horário absoluto permite comparar instantes. Um horário do Outlook sem offset mantém o valor apresentado pela caixa. Um campo ainda indisponível pode ficar vazio sem exigir conversão ou estimativa.

Os avisos de uma origem vinculada dependem de um sinal confirmado durante observações contínuas. Vincular uma aba, enriquecer um item, descobrir histórico ou percorrer uma lista antiga atualiza o recorte sem representar uma chegada. O app consulta a ponte periodicamente, recupera avisos pelo cursor de eventos e exibe o último snapshot de cada origem.

Quando a caixa permanece igual, a ponte responde à consulta condicional do Android com HTTP 304. O app reutiliza a resposta anterior para o mesmo cursor. As respostas com novos avisos ficam fora dessa reutilização.

## Histórico offline do Teams

O Android lê o índice local ao iniciar. Ao abrir um chat, consulta primeiro as seis conversas mantidas em memória e, se necessário, lê o arquivo daquela conversa em segundo plano. O app pode exibir a cópia salva enquanto busca mensagens mais recentes. Uma falha de leitura preserva a cópia disponível e o texto de uma prévia fica separado do histórico.

O índice e os históricos são comprimidos e criptografados separadamente, com o pareamento e o vínculo do Teams associados à cópia. O limite de 5 MiB inclui o índice e os arquivos de histórico. Consulte os [limites por conversa e as condições de remoção](INSTALACAO.md#uso-diário).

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
