[中文](./README.md) | [English](./README_EN.md) | Português (Brasil) | [Русский](./README_RU.md)

# Manga Translator para Android

O aplicativo detecta balões e textos soltos na arte, reconhece as falas e insere a tradução na página. Dá para traduzir capítulos inteiros, ler webtoons com rolagem contínua ou traduzir a tela de outro aplicativo. A tradução exige acesso a uma API de sua escolha. Requer Android 7.0 ou superior em um aparelho ARM64 (`arm64-v8a`).

[Baixar o APK](https://github.com/jedzqer/manga-translator-android/releases) · [Tutorial em português do Brasil](./Tutorial/Tutorial_PT_BR.md) · [Compilar o aplicativo](./BUILD.md)

| Original | Tradução |
| --- | --- |
| ![Original](./Tutorial/FirePunch.webp) | ![Tradução](./Tutorial/translated.webp) |

## Primeiros passos

1. Instale o APK. Nas configurações, abra **Configuração de IA** e salve um provedor com formato, URL e chave e adicione o identificador do modelo. Em **Escolher modelos de tradução**, selecione o modelo principal. O aplicativo aceita Chat compatível com OpenAI, OpenAI Responses e Gemini.
2. Defina o idioma de destino em **Idioma de destino da tradução** nas configurações. Na biblioteca, importe uma pasta de imagens ou arquivos CBZ, ZIP ou PDF. Escolha o idioma de origem nas opções da pasta.
3. Toque em **Traduzir**. Depois do processamento, abra o capítulo no leitor. Para combinar a cor das letras com a arte, toque em **Aplicar letreiramento** na pasta do capítulo. O resultado também aparece na exportação.

## Como escolher o modo de tradução

- **Tradução comum.** O OCR local reconhece as letras no aparelho, e o modelo recebe apenas o texto. Para inscrições difíceis, você pode enviar os trechos de baixa confiança para um segundo reconhecimento por API ou usar OCR por API em toda a página. Obras com texto original em russo exigem OCR por API ou tradução visual.
- **Tradução visual (VL).** Um modelo com suporte a imagens recebe a página com as regiões numeradas ou só as regiões de texto sobre fundo branco. É útil quando o desenho muda o sentido da fala.
- **Tradução rápida de texto completo.** O aplicativo processa grupos de páginas, acumula um glossário e atualiza uma sinopse. A primeira página leva mais tempo para ficar pronta. O modo ajuda a manter a continuidade da história e os nomes dos personagens.

## Versão totalmente offline

Se você prefere não configurar um serviço de IA e quer que a tradução aconteça toda no aparelho, experimente o [LongMaoManga](https://github.com/94486/longmaomanga), um fork offline deste projeto mantido pela comunidade. Ele usa modelos locais (PP-OCRv6 + VoxNexus-MT-0.6B) para detecção, OCR, tradução e aplicação do letreiramento, não solicita permissão de rede e mantém a biblioteca, a janela flutuante e o letreiramento do capítulo. Tradução on-line por IA, tradução visual (VL) e prompts personalizados não estão incluídos. Também é distribuído sob AGPL-3.0 e mantido por [94486](https://github.com/94486).

## Leitura, biblioteca e backup

Na biblioteca, você pode organizar capítulos em coleções, usar etiquetas e traduzir várias pastas de uma vez. O leitor oferece paginação horizontal, rolagem contínua, zoom e seleção manual de texto. O leitor e a janela flutuante têm ajustes próprios de tamanho e opacidade dos balões. Também é possível carregar uma fonte.

O idioma de destino independe da interface. Você pode indicar uma variante, como português brasileiro. A interface está disponível em português brasileiro, russo, inglês, chinês simplificado e chinês tradicional. Ao mudar o idioma, estilo ou modelo, as traduções salvas continuam disponíveis. Para substituí-las, selecione as páginas e solicite uma nova tradução. Se o processo for encerrado, inicie a tarefa novamente.

A V4 pode ser instalada junto com a versão anterior e mantém os dados separados. Exporte um backup nas configurações da versão anterior e importe-o na V4. Para transferir as chaves de API, inclua as configurações e marque a opção de incluir as chaves em texto simples.

As imagens ficam em `Android/data/com.manga.translate.v4/files/manga_library/`, o cache de OCR em `*.ocr.json` e o glossário em `glossary.json`. O app salva as traduções em um banco de dados SQLite privado. Antes de reinstalar, exporte um backup nas configurações. Você pode salvar o mangá com as traduções e o progresso de leitura, a configuração com perfis de API e fontes, ou ambos. As chaves de API ficam de fora por padrão. Se optar por incluí-las, qualquer pessoa com acesso ao ZIP poderá lê-las em texto simples.

## Compilação e licença

O [guia de compilação](./BUILD.md) reúne os requisitos, os comandos do Gradle e as instruções para baixar os modelos de OCR. O código-fonte e o modelo de segmentação incluído são distribuídos sob a [AGPL-3.0](./LICENSE).

[Avisos de terceiros](./THIRD_PARTY_NOTICES.md)

[Condições de uso dos modelos](./README_EN.md#license) · [Comunidade no Discord](https://discord.gg/qxfC2kqfr)
