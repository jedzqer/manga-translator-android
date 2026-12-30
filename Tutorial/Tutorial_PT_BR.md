[中文](./简中教程.md) | [English](./Tutorial_EN.md) | Português (Brasil) | [Русский](./Tutorial_RU.md)

# Como traduzir e ler mangás no Android

[Início](../README_PT_BR.md) · [Configurar a API](#2-conecte-o-modelo) · [Tradução flutuante](#tradução-sobre-outros-aplicativos) · [Backup](#exportação-e-troca-de-aparelho) · [Erros](#limites-do-modelo-e-falhas-nas-solicitações) · [Prompts](#estilo-de-tradução-e-prompts-personalizados)

## 1. Importe um capítulo

Na biblioteca, toque em **+**, crie uma pasta e adicione as imagens. Se o capítulo já estiver organizado, importe a pasta inteira. Uma pasta com subpastas de capítulos vira uma coleção. Também dá para selecionar vários arquivos CBZ, ZIP ou PDF de uma vez. Confira a ordem das páginas pelos nomes dos arquivos antes de traduzir.

## 2. Conecte o modelo

No painel do provedor, copie a URL da API, a chave e o identificador exato do modelo. Em **Configuração de IA**, salve o provedor com seu formato, URL e chave. Adicione o ID do modelo e confirme os recursos preenchidos pelo Models.dev. Em **Escolher modelos de tradução**, selecione o modelo principal e, se desejar, um modelo visual separado. Toque em **Buscar lista de modelos** para escolher um modelo disponível. Se a lista estiver vazia, confira a chave e a URL. Alguns serviços exigem que você digite o identificador manualmente.

Para Chat compatível com OpenAI, o aplicativo acrescenta `/chat/completions` à URL base. Para OpenAI Responses, acrescenta `/responses`. Inclua `/v1` se o provedor exigir. Por exemplo, a URL base da DeepSeek é `https://api.deepseek.com/v1`. Para acessar um servidor na rede local no Android 17 ou superior, conceda a permissão de rede local nas configurações.

## 3. Traduza as primeiras páginas

Defina o idioma em **Configurações → Idioma de destino da tradução**. Ele é independente do idioma da interface e pode ser qualquer idioma. Para uma linguagem regional mais natural, especifique a variante ou região, como **português brasileiro**, **francês do Canadá**, **chinês tradicional de Taiwan** ou **inglês americano**. O resultado depende do serviço e do modelo selecionados. Para ler um capítulo japonês em português, selecione japonês como idioma de origem na pasta. No primeiro teste, mantenha o OCR local e desative os modos de texto completo e de tradução visual. Toque em **Traduzir**. Se o original estiver em russo, use OCR por API ou um modelo visual, qualquer que seja o idioma de destino.

Abra o leitor depois do pré-processamento ou aguarde a notificação de conclusão. Para refazer a tradução, mantenha uma página pressionada na biblioteca, selecione as páginas desejadas e acione a retradução. Se o aplicativo for encerrado, inicie a tarefa manualmente. A tradução comum aproveita as páginas prontas e completa as que ainda têm balões sem tradução.

## 4. Aplique o letreiramento

Na pasta do capítulo traduzido, toque em **Aplicar letreiramento**. Para textos soltos e balões com contorno detectado, o aplicativo combina a cor das letras com a arte e, quando necessário, recompõe o fundo onde estava o texto original. O resultado aparece no leitor e nas páginas exportadas. Toque em **Desativar letreiramento** na mesma pasta para voltar à apresentação anterior.

No leitor, arraste um balão para corrigir sua posição. Se faltar uma fala, abra a edição, toque em **+**, desenhe um retângulo em torno do texto e confirme pelo botão de visto. Para diminuir as letras, ajuste o preenchimento de texto nas configurações dos balões normais. A faixa vai de 20% a 100% do tamanho calculado. Textos soltos têm um ajuste próprio. Se a tradução cobrir a borda do balão, aumente um pouco o recuo. Se as linhas da arte ficarem borradas, desative a adaptação automática ao fundo.

## Qualidade, custo e processamento dos capítulos

- **Economia.** Use OCR local e um modelo de texto. O aplicativo envia apenas o texto reconhecido. Se a fonte for difícil de ler, ative a complementação de baixa intensidade em **Configurações de OCR**. As regiões com baixa confiança vão para a API. Em páginas longas, o aplicativo divide os pedidos por trecho da imagem.
- **OCR por API.** Desative o OCR local para reconhecer todas as regiões online. Em **Escolher modelo de OCR**, selecione um modelo salvo que aceite imagens. A conexão usa as configurações do provedor desse modelo. O uso de OCR por API para seleções manuais tem um controle separado. O tempo limite do provedor vai de 30 a 1200 segundos.
- **Tradução visual.** O modelo visual selecionado traduz diretamente da imagem numerada. Envie a ilustração inteira para dar contexto à cena ou só as regiões de texto sobre fundo branco. Esse modo e a tradução rápida de texto completo são mutuamente exclusivos.
- **Texto completo.** Para cada grupo de páginas, o aplicativo reconhece as falas, extrai os nomes e atualiza a sinopse antes de traduzir. A sinopse, de até 6.000 caracteres, é salva por idioma de destino. Nos modos comum e visual, você pode desativar a inclusão de termos no glossário. Os termos já registrados continuam disponíveis como contexto.
- **Webtoons.** Escolha a rolagem contínua nas configurações de leitura da pasta. O aplicativo procura balões cortados na junção entre páginas vizinhas e reúne os trechos para a tradução. Os capítulos de uma coleção compartilham os ajustes de leitura e estilo.

## Tradução sobre outros aplicativos

Inicie a tradução flutuante na biblioteca, permita a sobreposição e a captura de tela e escolha o idioma de origem. Por padrão, um toque no botão flutuante traduz a tela, dois toques limpam os balões e um toque longo abre o menu. Nele você pode limitar a área de detecção, marcar uma fala manualmente ou encerrar a sessão. Os ajustes manuais duram até o próximo reconhecimento ou até o fechamento da janela.

No Android 12 ou superior, o modo translúcido deixa os toques passarem para o aplicativo de baixo e limita a opacidade a 80%. O modo opaco captura os toques enquanto exibe os balões. Atribua a limpeza da tela a pelo menos um gesto para voltar a interagir com o outro aplicativo. O tamanho das letras da janela flutuante tem seu próprio ajuste. Você também pode configurar outro modelo para tradução flutuante. Campos de API vazios usam os ajustes principais.

## Exportação e troca de aparelho

Abra o capítulo e exporte em CBZ, PDF ou imagens. A pasta padrão é `Documents/manga-translate`. Para levar a biblioteca com as traduções editáveis e o progresso de leitura a outro aparelho, exporte um backup nas configurações. Você também pode incluir os perfis dos provedores e as fontes. No aparelho novo, abra as configurações e importe o backup.

A V4 pode ser instalada junto com a versão anterior e mantém os dados separados. Exporte um backup nas configurações da versão anterior e importe-o na V4. Para transferir as chaves de API, inclua as configurações e marque a opção de incluir as chaves em texto simples.

**Copiar apenas a pasta dos mangás deixa de fora as novas traduções e edições.** O app exporta backups ZIP no formato v4 e ainda importa backups v2 e v3. Versões anteriores do app não conseguem abrir backups v4.

Por padrão, o backup não inclui chaves de API. Ao restaurar, o app só reutiliza uma chave local se o provedor, o protocolo e o endereço completo da API coincidirem. Em um aparelho novo, digite as chaves novamente. Se optar por incluí-las no backup, qualquer pessoa com acesso ao ZIP poderá lê-las em texto simples. Importe apenas backups de fontes confiáveis.

## Limites do modelo e falhas nas solicitações

O número de chamadas simultâneas vai de 1 a 100. Se receber o erro 429, reduza esse número e confira a cota do serviço. Cada pedido aceita de 1 a 500 páginas. Comece com 1 para testar e experimente de 5 a 15 com um modelo de texto. O modo visual agrupa até 50 páginas por pedido. Agrupar páginas dá contexto e reduz o número de pedidos de tradução. A cobrança pelo OCR continua separada. Se o tempo limite expirar, reduza o grupo e confira a conexão.

Nas configurações de contexto, informe os limites conhecidos de entrada, saída e contexto total em tokens. O aplicativo considera as instruções, o glossário e o espaço para a resposta ao dividir os pedidos entre páginas. Se uma página inteira exceder o limite, encurte as instruções ou escolha um modelo com contexto maior. O limite de saída de cada solicitação é configurado nos parâmetros do modelo.

## Estilo de tradução e prompts personalizados

Para mudar o tom das falas, defina um estilo nas configurações gerais ou na pasta. Os capítulos de uma coleção usam o estilo dela. Para alterar as instruções do modelo, escolha primeiro o idioma da interface do aplicativo, abra o editor de prompts nas configurações e selecione um dos sete modos. Exporte o JSON para usar como modelo. A importação de um único JSON abre um rascunho. Salve o modo atual para aplicar a mudança.

Para transferir todos os modos, use **Exportar pacote de prompts**. O ZIP contém sete arquivos do idioma atual, incluindo os rascunhos. Mantenha os nomes originais e os sete arquivos JSON na raiz do pacote. Na importação, o aplicativo valida o pacote inteiro e o salva imediatamente para o idioma atual. Cada JSON deve estar em UTF-8 e ter no máximo 256 KiB.

Preserve os campos do modelo, os marcadores `{{STYLE_HINT}}` e `<image>` e o formato da resposta. Nos prompts de tradução, mantenha também a variável obrigatória `{{TARGET_LANGUAGE}}`; removê-la ou alterá-la faz a validação falhar. Prompts de OCR não precisam dessa variável. Na tradução estruturada, cada `id` solicitado deve aparecer uma vez em `items`, com o campo `translation`. Uma tradução vazia remove a região do resultado. Teste as alterações em algumas páginas. Para tirar dúvidas, participe da comunidade. [Discord](https://discord.gg/qxfC2kqfr)
