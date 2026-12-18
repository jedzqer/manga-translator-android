[中文](./README.md) | [English](./README_EN.md) | Português (Brasil) | [Русский](./README_RU.md)

# Manga Translator para Android

O aplicativo detecta balões e textos soltos na arte, reconhece as falas e insere a tradução na página. Dá para traduzir capítulos inteiros, ler webtoons com rolagem contínua ou traduzir a tela de outro aplicativo. A tradução exige acesso a uma API de sua escolha. Requer Android 7.0 (API 24) ou superior.

[Baixar o APK](https://github.com/jedzqer/manga-translator-android/releases) · [Tutorial em português do Brasil](./Tutorial/Tutorial_PT_BR.md)

| Original | Tradução |

| --- | --- |
| ![Original](./Tutorial/FirePunch.webp) | ![Tradução](./Tutorial/translated.webp) |

## Primeiros passos

1. Instale o APK. Nas configurações, abra **Configuração de IA**: salve um provedor com formato, URL e chave e adicione o identificador do modelo. Em **Escolher modelos de tradução**, selecione o modelo principal. O aplicativo aceita Chat compatível com OpenAI, OpenAI Responses e Gemini.
2. Defina o idioma de destino em **Idioma de destino da tradução** nas configurações. Na biblioteca, importe uma pasta de imagens ou arquivos CBZ, ZIP ou PDF. Escolha o idioma de origem nas opções da pasta.
3. Toque em **Traduzir**. Depois do processamento, abra o capítulo no leitor. Para combinar a cor das letras com a arte, toque em **Aplicar letreiramento** na pasta do capítulo. O resultado também aparece na exportação.

## Como escolher o modo de tradução

- **Tradução comum.** O OCR local reconhece as letras no aparelho, e o modelo recebe apenas o texto. Para inscrições difíceis, você pode enviar os trechos de baixa confiança para um segundo reconhecimento por API ou usar OCR por API em toda a página. Obras com texto original em russo exigem OCR por API ou tradução visual.
- **Tradução visual (VL).** Um modelo com suporte a imagens recebe a página com as regiões numeradas ou só as regiões de texto sobre fundo branco. É útil quando o desenho muda o sentido da fala.
- **Tradução rápida de texto completo.** O aplicativo processa grupos de páginas, acumula um glossário e atualiza uma sinopse. A primeira página leva mais tempo para ficar pronta. O modo ajuda a manter a continuidade da história e os nomes dos personagens.

## Leitura, biblioteca e backup

Na biblioteca, você pode organizar capítulos em coleções, usar etiquetas e traduzir várias pastas de uma vez. O leitor oferece paginação horizontal, rolagem contínua, zoom e seleção manual de texto. O leitor e a janela flutuante têm ajustes próprios de tamanho e opacidade dos balões. Também é possível carregar uma fonte.

O idioma de destino pode ser informado manualmente em **Idioma de destino da tradução**, independentemente do idioma da interface. Para resultados mais naturais, especifique a variante ou região, como português brasileiro, francês do Canadá, chinês tradicional de Taiwan ou inglês americano. A interface está disponível em português brasileiro, russo, inglês, chinês simplificado e chinês tradicional. Ao mudar o idioma, estilo ou modelo, as traduções salvas continuam disponíveis. Para substituí-las, selecione as páginas e solicite uma nova tradução. Se o processo for encerrado, inicie a tarefa novamente.

A biblioteca fica em `Android/data/com.manga.translate.v3/files/manga_library/`. Os arquivos `*.json` guardam a tradução de cada página, `*.ocr.json` guarda o cache de OCR e `glossary.json` contém o glossário. Antes de reinstalar, exporte um backup nas configurações. Você pode salvar o mangá com as traduções e o progresso de leitura, a configuração com perfis de API, chaves e fontes, ou ambos. Guarde backups com chaves em local privado.

## Compilação e licença

Para compilar, instale o JDK 17, o Android SDK Platform 37 e o Build Tools 37.0.0. Indique o caminho do SDK em `ANDROID_HOME` ou em `sdk.dir` no arquivo `local.properties`. O repositório inclui o modelo de segmentação. Para usar OCR local, baixe os modelos PP-OCRv6 LiteRT e o modelo coreano em ONNX nos caminhos indicados. [Arquivos dos modelos e comandos de download](./README_EN.md#models-and-assets)

```bash
./gradlew :app:testDebugUnitTest
./gradlew :app:assembleDebug
```

O APK fica em `app/build/outputs/apk/debug/`. O código-fonte e o modelo de segmentação incluído são distribuídos sob a AGPL-3.0. Os modelos de terceiros têm licenças próprias. [Licença](./LICENSE) · [Condições de uso dos modelos](./README_EN.md#license) · [Comunidade no Discord](https://discord.gg/qxfC2kqfr)
