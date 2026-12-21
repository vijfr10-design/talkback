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

package com.vinicius.leitor.toque;

import android.accessibilityservice.AccessibilityService;
import android.graphics.Rect;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.view.accessibility.AccessibilityNodeInfo;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.talkback.Feedback;
import com.google.android.accessibility.talkback.Pipeline;
import com.google.android.accessibility.talkback.focusmanagement.interpreter.TouchExplorationInterpreter;
import com.google.android.accessibility.talkback.focusmanagement.record.FocusActionInfo;
import com.google.android.accessibility.utils.AccessibilityNodeInfoUtils;
import com.google.android.libraries.accessibility.utils.log.LogUtils;
import com.vinicius.leitor.velocidade.ConfigVelocidade;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * Toque direto, no estilo do Jieshuo.
 *
 * <p>No TalkBack, o cursor só vai para o elemento sob o dedo depois de duas etapas: primeiro o
 * leitor espera para ter certeza de que o toque não é um gesto e pede ao Android para entrar na
 * exploração por toque; depois o Android manda um evento de hover para o aplicativo, o aplicativo
 * avisa o leitor qual elemento está sob o dedo e só então o foco é posto. Encurtar a primeira
 * etapa faz o Android parar de entregar o toque ao reconhecedor de gestos antes da hora, e aí
 * deslizes e toques duplos viram exploração.
 *
 * <p>Aqui o leitor não pede nada ao Android: quando o dedo fica parado por {@link
 * ConfigVelocidade#esperaToqueDiretoMs()}, ele mesmo procura, nas janelas da tela, o elemento sob
 * o dedo e põe o foco nele. Enquanto o dedo arrasta, o foco acompanha. O reconhecedor de gestos
 * continua recebendo o toque inteiro, e o Android só passa para a exploração por toque no tempo
 * original do TalkBack; quando o hover dele chega, o elemento já está com o foco e não é falado
 * de novo.
 *
 * <p>Se o toque acabar sendo um toque duplo (ou toque duplo e segurar), o foco volta para o
 * elemento que estava focado antes, para ativar o que o usuário esperava. Se acabar sendo um
 * deslize, o foco fica no elemento tocado e o deslize anda a partir dele.
 *
 * <p>O teclado fica de fora (digitação ao levantar o dedo continua como no TalkBack), e com a
 * ampliação de tela ligada o toque direto não age, porque as coordenadas do dedo não batem com as
 * da tela ampliada.
 */
public final class ToqueDireto {

  private static final String TAG = "BBSR-ToqueDireto";

  /** Intervalo mínimo entre duas buscas do elemento sob o dedo durante o arrasto. */
  private static final long INTERVALO_BUSCA_ARRASTO_MS = 16;

  private static volatile @Nullable ToqueDireto instancia;

  private final AccessibilityService servico;
  private final TouchExplorationInterpreter interpretador;
  private final Pipeline.FeedbackReturner pipeline;
  private final Handler principal;
  private final HandlerThread linha;
  private final Handler fundo;
  private final int folgaToquePx;

  // Estado do toque atual. Escrito na thread de gestos, lido na thread de busca: protegido por
  // "this".
  private int geracao;
  private boolean dedoNaTela;
  private boolean acompanhando;
  private boolean ativo;
  private int displayId;
  private float xInicio;
  private float yInicio;
  private float xAtual;
  private float yAtual;
  private boolean buscaPendente;
  private volatile long ultimaBusca;
  private final Rect limitesUltimoNo = new Rect();
  private boolean temLimites;

  // Estado da sessão (do primeiro toque até o Android voltar ao estado livre). Só na thread
  // principal.
  private boolean focouNaSessao;
  private @Nullable AccessibilityNodeInfoCompat focoAntes;

  private ToqueDireto(
      AccessibilityService servico,
      TouchExplorationInterpreter interpretador,
      Pipeline.FeedbackReturner pipeline) {
    this.servico = servico;
    this.interpretador = interpretador;
    this.pipeline = pipeline;
    principal = new Handler(Looper.getMainLooper());
    linha = new HandlerThread("BBSR-ToqueDireto", Process.THREAD_PRIORITY_DEFAULT);
    linha.start();
    fundo = new Handler(linha.getLooper());
    folgaToquePx = ViewConfiguration.get(servico).getScaledTouchSlop();
  }

  /** Cria o toque direto. Chamado pelo serviço depois de montar o interpretador de toque. */
  public static void iniciar(
      AccessibilityService servico,
      TouchExplorationInterpreter interpretador,
      Pipeline.FeedbackReturner pipeline) {
    parar();
    instancia = new ToqueDireto(servico, interpretador, pipeline);
  }

  /** Desliga o toque direto. Chamado quando o serviço termina. */
  public static void parar() {
    ToqueDireto atual = instancia;
    instancia = null;
    if (atual != null) {
      atual.cancelar();
      atual.linha.quitSafely();
    }
  }

  /** O toque direto pronto para uso, ou nulo se desligado nas configurações ou sem serviço. */
  public static @Nullable ToqueDireto obter() {
    if (!ConfigVelocidade.toqueDiretoLigado()) {
      return null;
    }
    return instancia;
  }

  // -----------------------------------------------------------------------------------------------
  // Chamados pela thread de gestos (TouchInteractionMonitor), só no estado TOUCH_INTERACTING.

  /** Repassa cada evento de toque recebido enquanto o Android ainda não decidiu o que ele é. */
  public void aoMovimento(int displayId, MotionEvent evento) {
    switch (evento.getActionMasked()) {
      case MotionEvent.ACTION_DOWN -> aoEncostar(displayId, evento.getX(), evento.getY());
      case MotionEvent.ACTION_MOVE -> {
        if (evento.getPointerCount() == 1) {
          aoArrastar(evento.getX(), evento.getY());
        } else {
          cancelar();
        }
      }
      case MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> cancelar();
      case MotionEvent.ACTION_UP -> aoLevantar();
      default -> {}
    }
  }

  private void aoEncostar(int displayId, float x, float y) {
    final int minhaGeracao;
    synchronized (this) {
      geracao++;
      minhaGeracao = geracao;
      this.displayId = displayId;
      dedoNaTela = true;
      acompanhando = true;
      ativo = false;
      buscaPendente = false;
      temLimites = false;
      xInicio = x;
      yInicio = y;
      xAtual = x;
      yAtual = y;
    }
    principal.post(interpretador::novaInteracaoToqueDireto);
    fundo.postDelayed(
        () -> buscarEFocar(minhaGeracao, /* primeira= */ true),
        ConfigVelocidade.esperaToqueDiretoMs());
  }

  private void aoArrastar(float x, float y) {
    final int minhaGeracao;
    synchronized (this) {
      if (!acompanhando) {
        return;
      }
      xAtual = x;
      yAtual = y;
      if (!ativo) {
        // Antes do primeiro foco: o dedo saiu do lugar, então é o começo de um deslize. O foco
        // direto não acontece neste toque (se for exploração lenta, o Android assume depois).
        if (Math.hypot(x - xInicio, y - yInicio) > folgaToquePx) {
          acompanhando = false;
          geracao++;
        }
        return;
      }
      if (temLimites && limitesUltimoNo.contains((int) x, (int) y)) {
        return;
      }
      if (buscaPendente) {
        return;
      }
      buscaPendente = true;
      minhaGeracao = geracao;
    }
    long agora = SystemClock.uptimeMillis();
    long espera = Math.max(0, ultimaBusca + INTERVALO_BUSCA_ARRASTO_MS - agora);
    fundo.postDelayed(() -> buscarEFocar(minhaGeracao, /* primeira= */ false), espera);
  }

  private void aoLevantar() {
    synchronized (this) {
      dedoNaTela = false;
      acompanhando = false;
      if (!ativo) {
        // Toque curto, menor que a espera: pode ser o primeiro toque de um toque duplo.
        geracao++;
      }
      // Se já focou, uma busca do arrasto que esteja em andamento ainda termina: o foco fica no
      // último elemento sob o dedo.
    }
  }

  /**
   * Para de acompanhar o dedo e descarta buscas pendentes. Chamado quando um gesto começa, quando
   * entra um segundo dedo e quando o Android sai do estado de interação.
   */
  public void cancelar() {
    synchronized (this) {
      geracao++;
      acompanhando = false;
      buscaPendente = false;
    }
  }

  /** O Android voltou ao estado livre: a próxima interação começa do zero. */
  public void novaSessao() {
    cancelar();
    limparCopiasSessao();
    principal.post(
        () -> {
          focouNaSessao = false;
          focoAntes = null;
        });
  }

  /**
   * Um toque duplo foi reconhecido. Se o toque direto mudou o foco nesta sessão, devolve o foco ao
   * elemento de antes, sem falar, para o toque duplo ativar o que estava focado. Precisa ser
   * chamado antes de o gesto ser repassado para a thread principal (a ordem das mensagens garante
   * que o foco volta antes do clique).
   */
  public void antesDoToqueDuplo() {
    cancelar();
    // A copia da thread de gestos ja foi consumida por esta decisao; restaurar usa o
    // estado da thread principal. Limpar agora impede um toque duplo e segurar logo
    // depois de ler o estado velho desta sessao.
    limparCopiasSessao();
    principal.post(this::restaurarFocoAnterior);
  }

  /**
   * Um toque duplo e segurar foi reconhecido; o Android faz o clique longo logo em seguida, na
   * thread de gestos. Devolve o foco ao elemento de antes já, nesta thread.
   */
  public void antesDoToqueDuploESegurar() {
    cancelar();
    AccessibilityNodeInfoCompat anterior;
    boolean focou;
    synchronized (this) {
      anterior = focoAntesCopia;
      focou = focouNaSessaoCopia;
      // Consome as copias ja: sem limpar, a proxima interacao poderia reutilizar
      // este estado velho e jogar o clique longo no elemento errado.
      focoAntesCopia = null;
      focouNaSessaoCopia = false;
    }
    if (!focou) {
      return;
    }
    try {
      if (anterior != null) {
        // Se o elemento anterior sumiu ou foi reciclado, mantem o foco atual em vez
        // de limpa-lo: limpar faria o clique longo nao cair em elemento nenhum.
        if (anterior.refresh()) {
          anterior.performAction(AccessibilityNodeInfoCompat.ACTION_ACCESSIBILITY_FOCUS);
        }
      } else {
        AccessibilityNodeInfo foco = servico.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY);
        if (foco != null) {
          foco.performAction(AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS);
        }
      }
    } catch (RuntimeException e) {
      LogUtils.w(TAG, "Falha ao devolver o foco: %s", e);
    }
    principal.post(
        () -> {
          focouNaSessao = false;
          focoAntes = null;
        });
  }

  // Cópias do estado da sessão para a thread de gestos (atualizadas na thread principal).
  private @Nullable AccessibilityNodeInfoCompat focoAntesCopia;
  private boolean focouNaSessaoCopia;

  // -----------------------------------------------------------------------------------------------
  // Thread de busca.

  private void buscarEFocar(int minhaGeracao, boolean primeira) {
    final float x;
    final float y;
    final int display;
    synchronized (this) {
      buscaPendente = false;
      if (minhaGeracao != geracao) {
        return;
      }
      if (primeira) {
        if (!acompanhando) {
          return;
        }
        if (!dedoNaTela || Math.hypot(xAtual - xInicio, yAtual - yInicio) > folgaToquePx) {
          return;
        }
      }
      x = xAtual;
      y = yAtual;
      display = displayId;
    }
    ultimaBusca = SystemClock.uptimeMillis();
    if (ampliacaoLigada()) {
      return;
    }
    Rect limites = new Rect();
    AccessibilityNodeInfo tocado;
    try {
      tocado = BuscaPorPonto.noSobOPonto(servico, display, x, y, limites);
    } catch (RuntimeException e) {
      LogUtils.w(TAG, "Falha ao procurar o elemento sob o dedo: %s", e);
      return;
    }
    AccessibilityNodeInfoCompat tocadoCompat =
        tocado == null ? null : AccessibilityNodeInfoUtils.toCompat(tocado);
    // O mesmo criterio da exploracao por toque: o proprio no ou o primeiro ancestral
    // que deve receber o foco. Area vazia devolve um container de tela inteira nao
    // focavel; gravar os limites dele travaria o arrasto, porque todo movimento
    // dentro da tela seria ignorado sem busca nova.
    AccessibilityNodeInfoCompat focavel =
        tocadoCompat == null ? null : AccessibilityNodeInfoUtils.findFocusFromHover(tocadoCompat);
    Rect limitesFocavel = new Rect();
    if (focavel != null) {
      focavel.getBoundsInScreen(limitesFocavel);
      if (limitesFocavel.isEmpty()) {
        limitesFocavel.set(limites);
      }
    }
    synchronized (this) {
      if (minhaGeracao != geracao) {
        return;
      }
      ativo = true;
      if (focavel != null) {
        limitesUltimoNo.set(limitesFocavel);
        temLimites = true;
      } else {
        temLimites = false;
      }
      // Se o dedo andou enquanto procurávamos e já saiu deste elemento, procura de novo.
      if (focavel != null
          && acompanhando
          && !limitesUltimoNo.contains((int) xAtual, (int) yAtual)
          && !buscaPendente) {
        buscaPendente = true;
        fundo.post(() -> buscarEFocar(minhaGeracao, /* primeira= */ false));
      }
    }
    if (tocadoCompat == null || focavel == null) {
      return;
    }
    principal.post(() -> focarNaPrincipal(minhaGeracao, tocadoCompat, focavel));
  }

  private void focarNaPrincipal(
      int minhaGeracao, AccessibilityNodeInfoCompat tocado, AccessibilityNodeInfoCompat focavel) {
    synchronized (this) {
      if (minhaGeracao != geracao) {
        return;
      }
    }
    if (!focouNaSessao) {
      AccessibilityNodeInfo atual = servico.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY);
      focoAntes = atual == null ? null : AccessibilityNodeInfoUtils.toCompat(atual);
    }
    // Se o elemento já está focado, o TalkBack fala ele de novo, como quando se toca no elemento
    // atual na exploração normal.
    if (interpretador.injetarToqueDireto(tocado, focavel)) {
      marcarSessao();
    }
  }

  private void marcarSessao() {
    focouNaSessao = true;
    synchronized (this) {
      focoAntesCopia = focoAntes;
      focouNaSessaoCopia = true;
    }
  }

  private void limparCopiasSessao() {
    synchronized (this) {
      focoAntesCopia = null;
      focouNaSessaoCopia = false;
    }
  }

  private void restaurarFocoAnterior() {
    if (!focouNaSessao) {
      return;
    }
    AccessibilityNodeInfoCompat anterior = focoAntes;
    focouNaSessao = false;
    focoAntes = null;
    synchronized (this) {
      focoAntesCopia = null;
      focouNaSessaoCopia = false;
    }
    try {
      if (anterior != null && anterior.refresh()) {
        if (anterior.isAccessibilityFocused()) {
          return;
        }
        pipeline.returnFeedback(
            /* eventId= */ null,
            Feedback.focus(
                anterior,
                FocusActionInfo.builder()
                    .setSourceAction(FocusActionInfo.UNKNOWN)
                    .setForceMuteFeedback(true)
                    .build()));
        if (!anterior.refresh() || !anterior.isAccessibilityFocused()) {
          anterior.performAction(AccessibilityNodeInfoCompat.ACTION_ACCESSIBILITY_FOCUS);
        }
      } else if (anterior == null) {
        // Não havia foco antes: tira o foco do elemento tocado, para o toque duplo não ativá-lo.
        AccessibilityNodeInfo foco = servico.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY);
        if (foco != null) {
          foco.performAction(AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS);
        }
      }
      // Se havia foco antes mas ele sumiu ou foi reciclado (refresh falso), mantem o
      // foco atual: apagar aqui faria o toque duplo nao ativar nada.
    } catch (RuntimeException e) {
      LogUtils.w(TAG, "Falha ao devolver o foco: %s", e);
    }
  }

  private boolean ampliacaoLigada() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
      return false;
    }
    try {
      return servico.getMagnificationController().getScale() > 1.01f;
    } catch (RuntimeException e) {
      return false;
    }
  }
}
