/*
 * Copyright (C) 2026 Vinicius
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */

package com.vinicius.leitor.gestos;

import static com.google.android.accessibility.utils.output.SpeechController.QUEUE_MODE_FLUSH_ALL;

import android.content.SharedPreferences;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.telecom.TelecomManager;
import android.telephony.TelephonyManager;
import android.text.TextUtils;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import com.google.android.accessibility.talkback.Feedback;
import com.google.android.accessibility.talkback.Pipeline;
import com.google.android.accessibility.talkback.TalkBackService;
import com.google.android.accessibility.utils.Performance.EventId;
import com.google.android.accessibility.utils.SharedPreferencesUtils;
import com.google.android.accessibility.utils.output.FeedbackItem;
import com.google.android.accessibility.utils.output.SpeechController.SpeakOptions;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * Atalhos contextuais estilo Jieshuo: o mesmo gesto (direito ou esquerdo) faz a ação que combina
 * com o contexto da tela. A ordem de prioridade é chamada, diálogo, controle deslizante, campo
 * de texto, lista e, por último, palavra-chave. Cada contexto pode ser desligado nas
 * configurações; palavra-chave vem desligada. Sem contexto aplicável, fala "sem atalho aqui" e
 * não mexe no foco.
 */
public final class AtalhosContextuais {

  public static final String CHAVE_CHAMADA = "bbsr_atalho_chamada";
  public static final String CHAVE_DIALOGO = "bbsr_atalho_dialogo";
  public static final String CHAVE_SLIDER = "bbsr_atalho_slider";
  public static final String CHAVE_TEXTO = "bbsr_atalho_texto";
  public static final String CHAVE_LISTA = "bbsr_atalho_lista";
  public static final String CHAVE_PALAVRA = "bbsr_atalho_palavra_chave";
  public static final String CHAVE_PALAVRAS_DIREITO = "bbsr_atalho_palavras_direito";
  public static final String CHAVE_PALAVRAS_ESQUERDO = "bbsr_atalho_palavras_esquerdo";

  private static final int LIMITE_NOS = 4000;

  private static final String[] ROTULOS_PRINCIPAIS = {
    "ok", "confirmar", "confirma", "sim", "permitir", "continuar", "salvar", "enviar",
    "aceitar", "aplicar", "concluir", "pronto", "entendi", "confirm", "yes", "allow",
    "continue", "save", "send", "accept", "apply", "done", "got it"
  };
  private static final String[] ROTULOS_SECUNDARIOS = {
    "cancelar", "cancela", "voltar", "não", "nao", "fechar", "recusar", "negar", "depois",
    "agora não", "agora nao", "cancel", "back", "no", "close", "decline", "deny", "later",
    "not now"
  };
  // Negacao antes do verbo inverte o sentido: "Nao permitir" e "Nao salvar" sao o
  // botao de negar, nunca o principal. O mesmo vale para "do not allow" em ingles.
  private static final String[] NEGACOES = {
    "nao", "nunca", "jamais", "not", "never", "don't", "dont"
  };
  private static final String[] ROTULOS_ATENDER = {
    "atender", "aceitar chamada", "answer", "accept call"
  };
  private static final String[] ROTULOS_ENCERRAR = {
    "recusar", "rejeitar", "encerrar", "desligar", "decline", "reject", "end call", "hang up"
  };

  private AtalhosContextuais() {}

  /** Executa o atalho direito ({@code direito=true}) ou o esquerdo. Sempre consome o gesto. */
  public static boolean executar(
      TalkBackService servico, Pipeline.FeedbackReturner pipeline, EventId eventId,
      boolean direito) {
    SharedPreferences prefs = SharedPreferencesUtils.getSharedPreferences(servico);
    try {
      if (ligado(prefs, CHAVE_CHAMADA, true)
          && tentarChamada(servico, pipeline, eventId, direito)) {
        return true;
      }
      if (ligado(prefs, CHAVE_DIALOGO, true)
          && tentarDialogo(servico, pipeline, eventId, direito)) {
        return true;
      }
      AccessibilityNodeInfo foco = focoAcessibilidade(servico);
      AccessibilityNodeInfo focoEntrada = servico.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
      if (ligado(prefs, CHAVE_SLIDER, true)
          && tentarSlider(pipeline, eventId, direito, foco, focoEntrada)) {
        return true;
      }
      if (ligado(prefs, CHAVE_TEXTO, true)
          && tentarTexto(pipeline, eventId, direito, foco, focoEntrada)) {
        return true;
      }
      if (ligado(prefs, CHAVE_LISTA, true)
          && tentarLista(servico, pipeline, eventId, direito, foco)) {
        return true;
      }
      if (ligado(prefs, CHAVE_PALAVRA, false)
          && tentarPalavraChave(servico, pipeline, eventId, direito, prefs)) {
        return true;
      }
    } catch (RuntimeException e) {
      // Qualquer falha inesperada vira o aviso curto, sem derrubar o leitor.
    }
    falar(pipeline, eventId, "sem atalho aqui");
    return true;
  }

  private static boolean ligado(SharedPreferences prefs, String chave, boolean padrao) {
    return prefs.getBoolean(chave, padrao);
  }

  // ---------------------------------------------------------------- chamada

  private static boolean tentarChamada(
      TalkBackService servico, Pipeline.FeedbackReturner pipeline, EventId eventId,
      boolean direito) {
    int estado = estadoChamada(servico);
    if (estado != TelephonyManager.CALL_STATE_RINGING
        && estado != TelephonyManager.CALL_STATE_OFFHOOK) {
      return false;
    }
    TelecomManager telecom =
        (TelecomManager) servico.getSystemService(android.content.Context.TELECOM_SERVICE);
    if (direito) {
      if (estado == TelephonyManager.CALL_STATE_OFFHOOK) {
        falar(pipeline, eventId, "chamada em andamento");
        return true;
      }
      boolean atendeu = false;
      if (telecom != null) {
        try {
          telecom.acceptRingingCall();
          atendeu = true;
        } catch (RuntimeException e) {
          atendeu = false;
        }
      }
      if (!atendeu) {
        atendeu = clicarPorRotulo(servico, ROTULOS_ATENDER);
      }
      falar(pipeline, eventId, atendeu ? "atendendo" : "não foi possível atender");
      return true;
    }
    boolean encerrou = false;
    if (telecom != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
      try {
        encerrou = telecom.endCall();
      } catch (RuntimeException e) {
        encerrou = false;
      }
    }
    if (!encerrou) {
      encerrou = clicarPorRotulo(servico, ROTULOS_ENCERRAR);
    }
    falar(
        pipeline,
        eventId,
        encerrou
            ? (estado == TelephonyManager.CALL_STATE_RINGING
                ? "chamada recusada"
                : "chamada encerrada")
            : "não foi possível encerrar a chamada");
    return true;
  }

  private static int estadoChamada(TalkBackService servico) {
    try {
      TelephonyManager telefonia =
          (TelephonyManager) servico.getSystemService(android.content.Context.TELEPHONY_SERVICE);
      if (telefonia != null) {
        return telefonia.getCallState();
      }
    } catch (RuntimeException e) {
      // Sem permissão de telefone: não é contexto de chamada.
    }
    return TelephonyManager.CALL_STATE_IDLE;
  }

  // ---------------------------------------------------------------- diálogo

  private static boolean tentarDialogo(
      TalkBackService servico, Pipeline.FeedbackReturner pipeline, EventId eventId,
      boolean direito) {
    List<AccessibilityNodeInfo> raizes = raizes(servico);
    for (AccessibilityNodeInfo raiz : raizes) {
      // Janela pequena sozinha, ou lado a lado com outra sem sobrepor, e tela
      // dividida ou flutuante, nao dialogo: ai so a classe Dialog conta. O tamanho
      // so vale com outra janela atras, que e o caso de dialogo e folha inferior.
      if (!pareceDialogo(servico, raiz, temJanelaAtras(raiz, raizes))) {
        continue;
      }
      List<AccessibilityNodeInfo> botoes = new ArrayList<>();
      coletar(raiz, botoes);
      AccessibilityNodeInfo alvo =
          escolherBotao(
              botoes, direito ? ROTULOS_PRINCIPAIS : ROTULOS_SECUNDARIOS, direito, direito);
      if (alvo != null && clicar(alvo)) {
        falar(pipeline, eventId, rotulo(alvo));
        return true;
      }
      if (alvo == null) {
        // É diálogo, mas não tem o botão deste lado: não cai para outro contexto.
        falar(pipeline, eventId, "sem atalho aqui");
        return true;
      }
    }
    return false;
  }

  /** Verdadeiro quando outra janela de aplicativo esta atras desta, sobreposta a ela. */
  private static boolean temJanelaAtras(
      AccessibilityNodeInfo raiz, List<AccessibilityNodeInfo> raizes) {
    Rect limites = new Rect();
    raiz.getBoundsInScreen(limites);
    for (AccessibilityNodeInfo outra : raizes) {
      if (outra == raiz) {
        continue;
      }
      Rect limitesOutra = new Rect();
      outra.getBoundsInScreen(limitesOutra);
      Rect sobreposicao = new Rect(limites);
      if (sobreposicao.intersect(limitesOutra)
          && sobreposicao.width() > limites.width() / 2
          && sobreposicao.height() > limites.height() / 2) {
        return true;
      }
    }
    return false;
  }

  private static boolean pareceDialogo(
      TalkBackService servico, AccessibilityNodeInfo raiz, boolean tamanhoVale) {
    List<AccessibilityNodeInfo> nos = new ArrayList<>();
    coletar(raiz, nos);
    boolean temBotaoPrincipal = escolherBotao(nos, ROTULOS_PRINCIPAIS, true, true) != null;
    boolean temBotaoSecundario = escolherBotao(nos, ROTULOS_SECUNDARIOS, false, false) != null;
    if (!temBotaoPrincipal && !temBotaoSecundario) {
      return false;
    }
    for (AccessibilityNodeInfo no : nos) {
      CharSequence classe = no.getClassName();
      if (classe != null && classe.toString().contains("Dialog")) {
        return true;
      }
    }
    // Janela menor que a tela com botões de confirmar/cancelar é diálogo na prática,
    // mesmo quando o aplicativo monta o diálogo com vistas comuns.
    Rect limites = new Rect();
    raiz.getBoundsInScreen(limites);
    int larguraTela = servico.getResources().getDisplayMetrics().widthPixels;
    int alturaTela = servico.getResources().getDisplayMetrics().heightPixels;
    // Tela comum de aplicativo ocupa quase tudo; diálogo é menor nas duas dimensões,
    // ou é folha inferior ocupando só a parte de baixo. Sem isso, um botão "Enviar"
    // de tela normal seria apertado como se fosse diálogo.
    boolean menorNasDuas =
        limites.width() < larguraTela * 0.94f && limites.height() < alturaTela * 0.88f;
    boolean folhaInferior = limites.height() < alturaTela * 0.65f;
    return tamanhoVale && (menorNasDuas || folhaInferior);
  }

  private static @Nullable AccessibilityNodeInfo escolherBotao(
      List<AccessibilityNodeInfo> nos, String[] rotulos, boolean direito,
      boolean rejeitarNegacao) {
    AccessibilityNodeInfo melhor = null;
    int melhorPontos = -1;
    for (AccessibilityNodeInfo no : nos) {
      if (!no.isVisibleToUser() || !no.isEnabled()) {
        continue;
      }
      String texto = normalizar(rotulo(no));
      if (texto.isEmpty() || (rejeitarNegacao && temNegacao(texto))) {
        continue;
      }
      int pontos = -1;
      for (String rotulo : rotulos) {
        String esperado = normalizar(rotulo);
        if (texto.equals(esperado)) {
          pontos = Math.max(pontos, 3);
        } else if (texto.startsWith(esperado + " ") || texto.endsWith(" " + esperado)) {
          pontos = Math.max(pontos, 2);
        } else if ((" " + texto + " ").contains(" " + esperado + " ")) {
          // Palavra inteira no meio do rotulo. Trecho solto nao vale: "ok" esta em
          // "facebook" e "no" esta em "novo", e isso apertaria o botao errado.
          pontos = Math.max(pontos, 1);
        }
      }
      if (pontos < 0 || !clicavelOuPaiClicavel(no)) {
        continue;
      }
      if (pontos > melhorPontos) {
        melhor = no;
        melhorPontos = pontos;
      } else if (pontos == melhorPontos && melhor != null) {
        // Empate: botão principal costuma ficar à direita/embaixo; o secundário, à esquerda.
        Rect a = new Rect();
        Rect b = new Rect();
        no.getBoundsInScreen(a);
        melhor.getBoundsInScreen(b);
        boolean trocar = direito ? (a.left > b.left || a.top > b.top) : (a.left < b.left);
        if (trocar) {
          melhor = no;
        }
      }
    }
    return melhor;
  }

  private static boolean temNegacao(String textoNormalizado) {
    for (String palavra : textoNormalizado.split("[^\\p{L}\\p{N}']+")) {
      for (String negacao : NEGACOES) {
        if (palavra.equals(negacao)) {
          return true;
        }
      }
    }
    return false;
  }

  // ---------------------------------------------------------------- slider

  private static boolean tentarSlider(
      Pipeline.FeedbackReturner pipeline, EventId eventId, boolean direito,
      @Nullable AccessibilityNodeInfo foco, @Nullable AccessibilityNodeInfo focoEntrada) {
    AccessibilityNodeInfo slider = sliderDe(foco);
    if (slider == null) {
      slider = sliderDe(focoEntrada);
    }
    if (slider == null) {
      return false;
    }
    AccessibilityNodeInfo.RangeInfo faixa = slider.getRangeInfo();
    float minimo = faixa.getMin();
    float maximo = faixa.getMax();
    float atual = faixa.getCurrent();
    float passo = (maximo - minimo) * 0.05f;
    float novo = Math.max(minimo, Math.min(maximo, atual + (direito ? passo : -passo)));
    boolean mudou = false;
    if (suportaAcao(
        slider, AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.getId())) {
      Bundle argumentos = new Bundle();
      argumentos.putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, novo);
      mudou =
          slider.performAction(
              AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.getId(), argumentos);
    }
    if (!mudou) {
      int acao =
          direito
              ? AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD.getId()
              : AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD.getId();
      mudou = slider.performAction(acao);
    }
    if (!mudou) {
      falar(pipeline, eventId, "sem atalho aqui");
      return true;
    }
    // Reler o valor real: aplicativo com passo discreto arredonda o ajuste, e a
    // porcentagem falada tem que ser a que ficou, nao a que foi pedida.
    slider.refresh();
    AccessibilityNodeInfo.RangeInfo depois = slider.getRangeInfo();
    if (depois != null) {
      novo = depois.getCurrent();
    }
    if (maximo > minimo) {
      int porCento = Math.round((novo - minimo) * 100f / (maximo - minimo));
      falar(pipeline, eventId, porCento + " por cento");
    }
    return true;
  }

  private static @Nullable AccessibilityNodeInfo sliderDe(@Nullable AccessibilityNodeInfo no) {
    AccessibilityNodeInfo atual = no;
    for (int i = 0; atual != null && i < 4; i++) {
      if (atual.getRangeInfo() != null
          && (suportaAcao(
                  atual, AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.getId())
              || suportaAcao(
                  atual, AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD.getId())
              || classeContem(atual, "SeekBar")
              || classeContem(atual, "Slider"))) {
        return atual;
      }
      atual = atual.getParent();
    }
    return null;
  }

  // ---------------------------------------------------------------- texto

  private static boolean tentarTexto(
      Pipeline.FeedbackReturner pipeline, EventId eventId, boolean direito,
      @Nullable AccessibilityNodeInfo foco, @Nullable AccessibilityNodeInfo focoEntrada) {
    AccessibilityNodeInfo campo = campoTextoDe(focoEntrada);
    if (campo == null) {
      campo = campoTextoDe(foco);
    }
    if (campo == null) {
      return false;
    }
    CharSequence textoBruto = campo.getText();
    String texto = textoBruto == null ? "" : textoBruto.toString();
    int inicio = campo.getTextSelectionStart();
    int fim = campo.getTextSelectionEnd();
    if (inicio < 0 || fim < 0) {
      inicio = texto.length();
      fim = texto.length();
    }
    int cursor = direito ? Math.max(inicio, fim) : Math.min(inicio, fim);
    int novoCursor = direito ? Math.min(texto.length(), cursor + 1) : Math.max(0, cursor - 1);
    if (novoCursor == cursor) {
      falar(pipeline, eventId, direito ? "fim do texto" : "início do texto");
      return true;
    }
    Bundle argumentos = new Bundle();
    argumentos.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, novoCursor);
    argumentos.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, novoCursor);
    boolean moveu =
        campo.performAction(
            AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_SELECTION.getId(), argumentos);
    if (!moveu) {
      falar(pipeline, eventId, "sem atalho aqui");
      return true;
    }
    if (campo.isPassword()) {
      falar(pipeline, eventId, "caractere oculto");
    } else {
      int indice = direito ? cursor : novoCursor;
      char caractere = texto.charAt(indice);
      falar(pipeline, eventId, nomeDoCaractere(caractere));
    }
    return true;
  }

  private static @Nullable AccessibilityNodeInfo campoTextoDe(@Nullable AccessibilityNodeInfo no) {
    AccessibilityNodeInfo atual = no;
    for (int i = 0; atual != null && i < 4; i++) {
      if (atual.isEditable()
          && suportaAcao(
              atual, AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_SELECTION.getId())) {
        return atual;
      }
      atual = atual.getParent();
    }
    return null;
  }

  private static String nomeDoCaractere(char caractere) {
    switch (caractere) {
      case ' ':
        return "espaço";
      case '\n':
        return "quebra de linha";
      case '\t':
        return "tabulação";
      default:
        return String.valueOf(caractere);
    }
  }

  // ---------------------------------------------------------------- lista

  private static boolean tentarLista(
      TalkBackService servico, Pipeline.FeedbackReturner pipeline, EventId eventId,
      boolean direito, @Nullable AccessibilityNodeInfo foco) {
    AccessibilityNodeInfo raiz = servico.getRootInActiveWindow();
    if (raiz == null) {
      return false;
    }
    AccessibilityNodeInfo lista = listaDe(foco);
    if (lista == null) {
      // Sem foco dentro de uma lista, não é contexto de lista.
      return false;
    }
    List<AccessibilityNodeInfo> itens = itensPrincipais(servico, lista);
    if (itens.size() < 2) {
      return false;
    }
    int atual = indiceDoFoco(itens, foco);
    int destino = atual < 0 ? (direito ? 0 : itens.size() - 1) : atual + (direito ? 1 : -1);
    if (destino >= 0 && destino < itens.size()) {
      return focarItem(pipeline, eventId, itens.get(destino));
    }
    // Fim da parte visível: rola a lista e foca o primeiro item novo que aparecer.
    if (lista != null) {
      int acao =
          direito
              ? AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD.getId()
              : AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD.getId();
      if (lista.performAction(acao)) {
        List<String> assinaturasAntes = new ArrayList<>();
        for (AccessibilityNodeInfo item : itens) {
          assinaturasAntes.add(assinatura(item));
        }
        new Handler(Looper.getMainLooper())
            .postDelayed(
                () -> focarAposRolagem(servico, pipeline, eventId, direito, assinaturasAntes),
                350);
        return true;
      }
    }
    falar(pipeline, eventId, direito ? "fim da lista" : "início da lista");
    return true;
  }

  private static void focarAposRolagem(
      TalkBackService servico, Pipeline.FeedbackReturner pipeline, EventId eventId,
      boolean direito, List<String> assinaturasAntes) {
    try {
      AccessibilityNodeInfo raiz = servico.getRootInActiveWindow();
      if (raiz == null) {
        falar(pipeline, eventId, direito ? "fim da lista" : "início da lista");
        return;
      }
      AccessibilityNodeInfo lista = listaDe(focoAcessibilidade(servico));
      List<AccessibilityNodeInfo> itens =
          itensPrincipais(servico, lista != null ? lista : raiz);
      AccessibilityNodeInfo destino = null;
      if (direito) {
        for (AccessibilityNodeInfo item : itens) {
          if (!assinaturasAntes.contains(assinatura(item))) {
            destino = item;
            break;
          }
        }
        if (destino == null && !itens.isEmpty()) {
          destino = itens.get(itens.size() - 1);
        }
      } else {
        for (int i = itens.size() - 1; i >= 0; i--) {
          if (!assinaturasAntes.contains(assinatura(itens.get(i)))) {
            destino = itens.get(i);
            break;
          }
        }
        if (destino == null && !itens.isEmpty()) {
          destino = itens.get(0);
        }
      }
      if (destino == null || !focarItem(pipeline, eventId, destino)) {
        falar(pipeline, eventId, direito ? "fim da lista" : "início da lista");
      }
    } catch (RuntimeException e) {
      falar(pipeline, eventId, direito ? "fim da lista" : "início da lista");
    }
  }

  private static boolean focarItem(
      Pipeline.FeedbackReturner pipeline, EventId eventId, AccessibilityNodeInfo item) {
    boolean focou =
        item.performAction(
            AccessibilityNodeInfo.AccessibilityAction.ACTION_ACCESSIBILITY_FOCUS.getId());
    if (!focou) {
      falar(pipeline, eventId, "sem atalho aqui");
    }
    // Com o foco aplicado, o próprio leitor anuncia o item; não falar por cima.
    return true;
  }

  private static @Nullable AccessibilityNodeInfo listaDe(@Nullable AccessibilityNodeInfo no) {
    AccessibilityNodeInfo atual = no == null ? null : no.getParent();
    for (int i = 0; atual != null && i < 12; i++) {
      if (atual.getCollectionInfo() != null
          || classeContem(atual, "RecyclerView")
          || classeContem(atual, "ListView")
          || classeContem(atual, "GridView")
          || classeContem(atual, "AbsListView")) {
        return atual;
      }
      atual = atual.getParent();
    }
    return null;
  }

  /**
   * Itens principais da lista: linhas largas com texto, focáveis ou clicáveis. Botões, chaves,
   * caixas de seleção e outros controles secundários ficam de fora, que é o ponto do atalho.
   */
  private static List<AccessibilityNodeInfo> itensPrincipais(
      TalkBackService servico, AccessibilityNodeInfo raiz) {
    List<AccessibilityNodeInfo> nos = new ArrayList<>();
    coletar(raiz, nos);
    int larguraTela = servico.getResources().getDisplayMetrics().widthPixels;
    float densidade = servico.getResources().getDisplayMetrics().density;
    List<AccessibilityNodeInfo> itens = new ArrayList<>();
    for (AccessibilityNodeInfo no : nos) {
      if (!no.isVisibleToUser() || !no.isEnabled() || ehControleSecundario(no)) {
        continue;
      }
      if (!no.isFocusable() && !no.isClickable() && !no.isAccessibilityFocused()) {
        continue;
      }
      Rect limites = new Rect();
      no.getBoundsInScreen(limites);
      boolean linhaLarga = limites.width() >= larguraTela * 0.5f;
      boolean alturaDeLinha = limites.height() >= 40 * densidade;
      if (!linhaLarga || !alturaDeLinha) {
        continue;
      }
      if (rotulo(no).isEmpty() && textoDosFilhos(no).isEmpty()) {
        continue;
      }
      itens.add(no);
    }
    // Se uma linha e um filho dela entraram, fica só a linha (o ancestral mais largo).
    List<AccessibilityNodeInfo> semFilhos = new ArrayList<>();
    for (AccessibilityNodeInfo item : itens) {
      boolean filhoDeOutro = false;
      for (AccessibilityNodeInfo outro : itens) {
        if (item != outro && contem(outro, item)) {
          filhoDeOutro = true;
          break;
        }
      }
      if (!filhoDeOutro) {
        semFilhos.add(item);
      }
    }
    semFilhos.sort(
        Comparator.comparingInt(
                (AccessibilityNodeInfo no) -> {
                  Rect r = new Rect();
                  no.getBoundsInScreen(r);
                  return r.top;
                })
            .thenComparingInt(
                no -> {
                  Rect r = new Rect();
                  no.getBoundsInScreen(r);
                  return r.left;
                }));
    return semFilhos;
  }

  private static boolean ehControleSecundario(AccessibilityNodeInfo no) {
    return classeContem(no, "Button")
        || classeContem(no, "Switch")
        || classeContem(no, "CheckBox")
        || classeContem(no, "RadioButton")
        || classeContem(no, "Toggle")
        || classeContem(no, "SeekBar")
        || classeContem(no, "Slider")
        || classeContem(no, "EditText")
        || classeContem(no, "Spinner")
        || no.getRangeInfo() != null
        || no.isEditable()
        || no.isCheckable();
  }

  private static int indiceDoFoco(
      List<AccessibilityNodeInfo> itens, @Nullable AccessibilityNodeInfo foco) {
    if (foco == null) {
      return -1;
    }
    for (int i = 0; i < itens.size(); i++) {
      AccessibilityNodeInfo item = itens.get(i);
      if (mesmoNo(item, foco) || contem(item, foco) || contem(foco, item)) {
        return i;
      }
    }
    // Foco num controle secundário dentro de uma linha: acha a linha pelos limites.
    Rect limitesFoco = new Rect();
    foco.getBoundsInScreen(limitesFoco);
    int melhor = -1;
    for (int i = 0; i < itens.size(); i++) {
      Rect limites = new Rect();
      itens.get(i).getBoundsInScreen(limites);
      if (limites.contains(limitesFoco.centerX(), limitesFoco.centerY())) {
        melhor = i;
      }
    }
    return melhor;
  }

  // ---------------------------------------------------------------- palavra-chave

  private static boolean tentarPalavraChave(
      TalkBackService servico, Pipeline.FeedbackReturner pipeline, EventId eventId,
      boolean direito, SharedPreferences prefs) {
    String guardadas =
        prefs.getString(direito ? CHAVE_PALAVRAS_DIREITO : CHAVE_PALAVRAS_ESQUERDO, "");
    if (TextUtils.isEmpty(guardadas)) {
      return false;
    }
    List<String> palavras = new ArrayList<>();
    for (String parte : guardadas.split("[,;\\n]")) {
      String palavra = normalizar(parte.trim());
      if (!palavra.isEmpty()) {
        palavras.add(palavra);
      }
    }
    if (palavras.isEmpty()) {
      return false;
    }
    AccessibilityNodeInfo melhor = null;
    int melhorPontos = -1;
    for (AccessibilityNodeInfo raiz : raizes(servico)) {
      List<AccessibilityNodeInfo> nos = new ArrayList<>();
      coletar(raiz, nos);
      for (AccessibilityNodeInfo no : nos) {
        if (!no.isVisibleToUser() || !no.isEnabled() || !clicavelOuPaiClicavel(no)) {
          continue;
        }
        String texto = normalizar(rotulo(no));
        if (texto.isEmpty()) {
          continue;
        }
        int pontos = -1;
        for (String palavra : palavras) {
          if (texto.equals(palavra)) {
            pontos = Math.max(pontos, 3);
          } else if (texto.startsWith(palavra + " ") || texto.endsWith(" " + palavra)) {
            pontos = Math.max(pontos, 2);
          } else if ((" " + texto + " ").contains(" " + palavra + " ")) {
            // Palavra inteira, como no dialogo: "ok" nao pode apertar "Facebook".
            pontos = Math.max(pontos, 1);
          }
        }
        if (pontos > melhorPontos
            || (pontos == melhorPontos
                && pontos >= 0
                && melhor != null
                && rotulo(no).length() < rotulo(melhor).length())) {
          melhor = no;
          melhorPontos = pontos;
        }
      }
    }
    if (melhor != null && clicar(melhor)) {
      falar(pipeline, eventId, rotulo(melhor));
      return true;
    }
    return false;
  }

  // ---------------------------------------------------------------- utilidades

  private static @Nullable AccessibilityNodeInfo focoAcessibilidade(TalkBackService servico) {
    AccessibilityNodeInfo foco = servico.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY);
    if (foco != null) {
      return foco;
    }
    AccessibilityNodeInfo raiz = servico.getRootInActiveWindow();
    return raiz == null ? null : raiz.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY);
  }

  private static List<AccessibilityNodeInfo> raizes(TalkBackService servico) {
    List<AccessibilityNodeInfo> raizes = new ArrayList<>();
    try {
      List<AccessibilityWindowInfo> janelas = servico.getWindows();
      if (janelas != null) {
        // Janela ativa primeiro: é onde o diálogo costuma estar.
        janelas.sort(
            (a, b) -> Boolean.compare(b.isActive(), a.isActive()));
        for (AccessibilityWindowInfo janela : janelas) {
          // Fora janelas do sistema e do teclado: a barra de navegação tem botão "Voltar"
          // e seria confundida com diálogo.
          if (janela.getType() != AccessibilityWindowInfo.TYPE_APPLICATION
              && janela.getType() != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) {
            continue;
          }
          AccessibilityNodeInfo raiz = janela.getRoot();
          if (raiz != null) {
            raizes.add(raiz);
          }
        }
      }
    } catch (RuntimeException e) {
      // Sem janelas: usa só a janela ativa abaixo.
    }
    if (raizes.isEmpty()) {
      AccessibilityNodeInfo raiz = servico.getRootInActiveWindow();
      if (raiz != null) {
        raizes.add(raiz);
      }
    }
    return raizes;
  }

  private static void coletar(AccessibilityNodeInfo raiz, List<AccessibilityNodeInfo> saida) {
    coletar(raiz, saida, 0);
  }

  private static void coletar(
      AccessibilityNodeInfo no, List<AccessibilityNodeInfo> saida, int profundidade) {
    if (no == null || profundidade > 40 || saida.size() >= LIMITE_NOS) {
      return;
    }
    saida.add(no);
    for (int i = 0; i < no.getChildCount(); i++) {
      AccessibilityNodeInfo filho = no.getChild(i);
      if (filho != null) {
        coletar(filho, saida, profundidade + 1);
      }
    }
  }

  private static String rotulo(AccessibilityNodeInfo no) {
    CharSequence descricao = no.getContentDescription();
    if (!TextUtils.isEmpty(descricao)) {
      return descricao.toString().trim();
    }
    CharSequence texto = no.getText();
    return texto == null ? "" : texto.toString().trim();
  }

  private static String textoDosFilhos(AccessibilityNodeInfo no) {
    StringBuilder texto = new StringBuilder();
    List<AccessibilityNodeInfo> nos = new ArrayList<>();
    coletar(no, nos);
    for (AccessibilityNodeInfo filho : nos) {
      String rotulo = rotulo(filho);
      if (!rotulo.isEmpty()) {
        if (texto.length() > 0) {
          texto.append(' ');
        }
        texto.append(rotulo);
      }
    }
    return texto.toString();
  }

  private static String assinatura(AccessibilityNodeInfo no) {
    String texto = rotulo(no);
    if (texto.isEmpty()) {
      texto = textoDosFilhos(no);
    }
    // Sem os limites: depois de rolar, os itens mudam de posição e a assinatura
    // precisa continuar reconhecendo o mesmo item pelo texto.
    return texto;
  }

  private static boolean mesmoNo(AccessibilityNodeInfo a, AccessibilityNodeInfo b) {
    if (a == b) {
      return true;
    }
    Rect limitesA = new Rect();
    Rect limitesB = new Rect();
    a.getBoundsInScreen(limitesA);
    b.getBoundsInScreen(limitesB);
    return limitesA.equals(limitesB)
        && TextUtils.equals(a.getClassName(), b.getClassName())
        && TextUtils.equals(a.getPackageName(), b.getPackageName())
        && rotulo(a).equals(rotulo(b));
  }

  private static boolean contem(AccessibilityNodeInfo ancestral, AccessibilityNodeInfo no) {
    AccessibilityNodeInfo atual = no.getParent();
    for (int i = 0; atual != null && i < 20; i++) {
      if (mesmoNo(atual, ancestral)) {
        return true;
      }
      atual = atual.getParent();
    }
    return false;
  }

  private static boolean clicavelOuPaiClicavel(AccessibilityNodeInfo no) {
    AccessibilityNodeInfo atual = no;
    for (int i = 0; atual != null && i < 4; i++) {
      if (atual.isClickable() && atual.isEnabled()) {
        return true;
      }
      atual = atual.getParent();
    }
    return false;
  }

  private static boolean clicar(AccessibilityNodeInfo no) {
    AccessibilityNodeInfo atual = no;
    for (int i = 0; atual != null && i < 4; i++) {
      if (atual.isClickable() && atual.isEnabled()
          && atual.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
        return true;
      }
      atual = atual.getParent();
    }
    return false;
  }

  private static boolean clicarPorRotulo(TalkBackService servico, String[] rotulos) {
    for (AccessibilityNodeInfo raiz : raizes(servico)) {
      List<AccessibilityNodeInfo> nos = new ArrayList<>();
      coletar(raiz, nos);
      AccessibilityNodeInfo alvo = escolherBotao(nos, rotulos, true, rotulos == ROTULOS_ATENDER);
      if (alvo != null && clicar(alvo)) {
        return true;
      }
    }
    return false;
  }

  private static boolean suportaAcao(AccessibilityNodeInfo no, int acao) {
    for (AccessibilityNodeInfo.AccessibilityAction disponivel : no.getActionList()) {
      if (disponivel.getId() == acao) {
        return true;
      }
    }
    return false;
  }

  private static boolean classeContem(AccessibilityNodeInfo no, String trecho) {
    CharSequence classe = no.getClassName();
    return classe != null && classe.toString().contains(trecho);
  }

  private static String normalizar(String texto) {
    String semAcento =
        Normalizer.normalize(texto, Normalizer.Form.NFD).replaceAll("\\p{M}", "");
    return semAcento.toLowerCase(Locale.ROOT).trim();
  }

  private static void falar(Pipeline.FeedbackReturner pipeline, EventId eventId, String texto) {
    if (texto == null || texto.isEmpty()) {
      return;
    }
    pipeline.returnFeedback(
        eventId,
        Feedback.speech(
            texto,
            SpeakOptions.create()
                .setQueueMode(QUEUE_MODE_FLUSH_ALL)
                .setFlags(FeedbackItem.FLAG_FORCE_FEEDBACK)));
  }
}
