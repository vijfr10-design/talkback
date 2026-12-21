/*
 * Copyright (C) 2017 The Android Open Source Project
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

package com.google.android.accessibility.talkback.focusmanagement.interpreter;

import static com.google.android.accessibility.utils.monitor.InputModeTracker.INPUT_MODE_TOUCH;

import android.os.Message;
import android.view.accessibility.AccessibilityEvent;
import androidx.annotation.Nullable;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.talkback.focusmanagement.action.TouchExplorationAction;
import com.google.android.accessibility.utils.AccessibilityEventListener;
import com.google.android.accessibility.utils.AccessibilityNodeInfoUtils;
import com.google.android.accessibility.utils.FeatureSupport;
import com.google.android.accessibility.utils.Performance.EventId;
import com.google.android.accessibility.utils.WeakReferenceHandler;
import com.google.android.accessibility.utils.monitor.InputModeTracker;
import com.google.android.libraries.accessibility.utils.log.LogUtils;
import java.util.ArrayList;
import java.util.List;
import com.vinicius.leitor.velocidade.ConfigVelocidade;

/**
 * Interprets {@link AccessibilityEvent} for touch exploration actions.
 *
 * <p>This class handles the events during touch exploration, and works around some unexpected
 * events:
 *
 * <ul>
 *   <li>Filters duplicated {@link AccessibilityEvent#TYPE_VIEW_HOVER_ENTER} events from a single
 *       hover enter action.
 *   <li>Filters unexpected {@link AccessibilityEvent#TYPE_VIEW_HOVER_ENTER} events from container
 *       node when touching on a child node.
 * </ul>
 */
public class TouchExplorationInterpreter implements AccessibilityEventListener {

  private static final String TAG = "TouchExplorationInterpreter";

  /** Listens to {@link TouchExplorationAction}. */
  public interface TouchExplorationActionListener {

    /**
     * Callback when the user performs a touch exploration action.
     *
     * @return {@code true} if any accessibility action is successfully performed.
     */
    boolean onTouchExplorationAction(TouchExplorationAction action, EventId eventId);
  }

  private static final int EVENT_MASK =
      AccessibilityEvent.TYPE_TOUCH_INTERACTION_START
          | AccessibilityEvent.TYPE_TOUCH_INTERACTION_END
          | AccessibilityEvent.TYPE_VIEW_HOVER_ENTER;

  private final InputModeTracker inputModeTracker;
  private final PostDelayHandler postDelayHandler;

  private AccessibilityNodeInfoCompat lastTouchedNode;

  // Bro Blind Screen Reader, toque direto: elemento em que o próprio leitor pôs o foco nesta
  // interação, antes de o Android mandar o hover. O hover que chega depois para o mesmo elemento
  // não é repassado, senão o elemento seria falado duas vezes.
  @Nullable private AccessibilityNodeInfoCompat noToqueDireto;

  private final List<TouchExplorationActionListener> listeners = new ArrayList<>();

  public TouchExplorationInterpreter(InputModeTracker inputModeTracker) {
    this.inputModeTracker = inputModeTracker;
    postDelayHandler = new PostDelayHandler(this);
  }

  public void addTouchExplorationActionListener(TouchExplorationActionListener listener) {
    if (listener == null) {
      throw new IllegalArgumentException("Listener must not be null.");
    }
    listeners.add(listener);
  }

  @Override
  public int getEventTypes() {
    return EVENT_MASK;
  }

  @Override
  public void onAccessibilityEvent(AccessibilityEvent event, EventId eventId) {
    final boolean result;
    switch (event.getEventType()) {
      case AccessibilityEvent.TYPE_TOUCH_INTERACTION_START ->
          result = handleTouchInteractionStartEvent(eventId);
      case AccessibilityEvent.TYPE_TOUCH_INTERACTION_END -> {
        if (FeatureSupport.hoverEventOutOfOrder()) {
          // REFERTO. In some case, framework sends a Hover_Enter event enter after
          // User_Interaction_end event. Defer the action for workaround.
          result = false;
          postDelayHandler.postDelayTouchEndAction(eventId);
        } else {
          result = handleTouchInteractionEndEvent(eventId);
        }
      }
      default -> result = handleHoverEnterEvent(event, eventId);
    }
    if (result) {
      setInputTouchMode();
    }
  }

  /** @return {@code true} if any accessibility action is successfully performed. */
  private boolean handleTouchInteractionStartEvent(EventId eventId) {
    postDelayHandler.executePendingTouchEndAction();
    setLastTouchedNode(/*touchedNode= */ null);
    postDelayHandler.cancelPendingEmptyTouchAction(/* dispatchPendingActionImmediately= */ false);
    LogUtils.v(
        TAG,
        "handleTouchInteractionStartEvent: TOUCH_INTERACTION_START,"
            + " touchedFocusableNode=null");
    return dispatchTouchExplorationAction(
        new TouchExplorationAction(
            TouchExplorationAction.TOUCH_INTERACTION_START, /* touchedFocusableNode= */ null),
        eventId);
  }

  /** @return {@code true} if any accessibility action is successfully performed. */
  private boolean handleTouchInteractionEndEvent(EventId eventId) {
    setLastTouchedNode(/*touchedNode= */ null);
    // Dispatch pending empty touch action immediately.
    postDelayHandler.cancelPendingEmptyTouchAction(/* dispatchPendingActionImmediately= */ true);
    LogUtils.v(
        TAG,
        "handleTouchInteractionEndEvent: TOUCH_INTERACTION_END," + " touchedFocusableNode=null");
    return dispatchTouchExplorationAction(
        new TouchExplorationAction(
            TouchExplorationAction.TOUCH_INTERACTION_END, /* touchedFocusableNode= */ null),
        eventId);
  }

  /** @return {@code true} if any accessibility action is successfully performed. */
  private boolean handleHoverEnterEvent(AccessibilityEvent event, EventId eventId) {
    final AccessibilityNodeInfoCompat touchedNode =
        AccessibilityNodeInfoUtils.toCompat(event.getSource());
    if (touchedNode == null) {
      // Invalid event.
      return false;
    }
    if (touchedNode.equals(lastTouchedNode)) {
      // If two consecutive Hover_Enter events have the same source node, we won't dispatch it
      // because it doesn't change anything.
      return false;
    }

    setLastTouchedNode(touchedNode);

    final AccessibilityNodeInfoCompat touchedFocusableNode =
        AccessibilityNodeInfoUtils.findFocusFromHover(touchedNode);
    if (touchedFocusableNode != null && touchedFocusableNode.equals(noToqueDireto)) {
      // O toque direto já pôs o foco neste elemento nesta interação.
      postDelayHandler.cancelPendingEmptyTouchAction(/* dispatchPendingActionImmediately= */ false);
      return false;
    }
    noToqueDireto = null;
    LogUtils.v(
        TAG,
        "handleHoverEnterEvent: touchedNode=%s, touchedFocusableNode=%s",
        touchedNode,
        touchedFocusableNode);

    if (touchedFocusableNode == null) {
      // REFERTO. If no focusable node is being touched, don't dispatch empty touch
      // event immediately. Instead, we post delay to dispatch it. If we receive hover enter event
      // from other node before timeout, we cancel this post-delayed action.
      postDelayHandler.postDelayEmptyTouchAction(eventId);
    } else {
      postDelayHandler.cancelPendingEmptyTouchAction(/* dispatchPendingActionImmediately= */ false);
      LogUtils.v(
          TAG, "handleHoverEnterEvent: HOVER_ENTER, touchedFocusableNode=%s", touchedFocusableNode);
      return dispatchTouchExplorationAction(
          new TouchExplorationAction(TouchExplorationAction.HOVER_ENTER, touchedFocusableNode),
          eventId);
    }
    return false;
  }

  /**
   * Bro Blind Screen Reader, toque direto: trata o elemento achado pelo próprio leitor sob o dedo
   * como se o Android tivesse mandado o hover dele. Assim o caminho do foco, da fala, dos sons e
   * da digitação é exatamente o mesmo da exploração por toque normal. Roda na thread principal.
   *
   * @param tocado o nó mais fundo sob o dedo
   * @param focavel o elemento que deve receber o foco (o próprio nó ou um ancestral)
   * @return verdadeiro se o foco foi posto
   */
  public boolean injetarToqueDireto(
      AccessibilityNodeInfoCompat tocado, AccessibilityNodeInfoCompat focavel) {
    if (focavel == null || focavel.equals(noToqueDireto)) {
      return false;
    }
    boolean result =
        dispatchTouchExplorationAction(
            new TouchExplorationAction(TouchExplorationAction.HOVER_ENTER, focavel),
            /* eventId= */ null);
    if (result) {
      // So grava como ja tocado depois do despacho dar certo. Gravar antes fazia o
      // hover real do Android para o mesmo elemento ser descartado quando a injecao
      // falhava, e o usuario ouvia silencio ou o elemento anterior.
      setLastTouchedNode(tocado);
      noToqueDireto = focavel;
      postDelayHandler.cancelPendingEmptyTouchAction(/* dispatchPendingActionImmediately= */ false);
      setInputTouchMode();
    }
    return result;
  }

  /** Bro Blind Screen Reader, toque direto: o dedo encostou de novo, começa uma interação nova. */
  public void novaInteracaoToqueDireto() {
    noToqueDireto = null;
  }

  /** @return {@code true} if any accessibility action is successfully performed. */
  private boolean dispatchTouchExplorationAction(TouchExplorationAction action, EventId eventId) {
    boolean result = false;
      for (TouchExplorationActionListener listener : listeners) {
        result |= listener.onTouchExplorationAction(action, eventId);
      }
    return result;
  }

  private void setInputTouchMode() {
    inputModeTracker.setInputMode(INPUT_MODE_TOUCH);
  }

  /** Saves the last touched node. */
  private void setLastTouchedNode(@Nullable AccessibilityNodeInfoCompat touchedNode) {
    lastTouchedNode = touchedNode;
  }

  /**
   * A {@link WeakReferenceHandler} to post delay dispatching empty touch action.
   *
   * <p>An empty touch action is defined as hovering enter non accessibility focusable node.
   */
  private static final class PostDelayHandler
      extends WeakReferenceHandler<TouchExplorationInterpreter> {
    // Bro Blind Screen Reader: os valores (originais 100 e 70 ms) agora vêm de
    // ConfigVelocidade.toqueAreaVaziaMs() e fimDoToqueMs(), ajustáveis na seção Velocidade.

    private static final int MSG_EMPTY_TOUCH_ACTION = 0;
    private static final int MSG_TOUCH_END_ACTION = 1;
    /**
     * A temp variable to save {@link EventId} of pending {@link
     * TouchExplorationAction#TOUCH_INTERACTION_END}
     */
    @Nullable private EventId touchEndEventId = null;

    PostDelayHandler(TouchExplorationInterpreter parent) {
      super(parent);
    }

    @Override
    protected void handleMessage(Message msg, TouchExplorationInterpreter parent) {
      if (msg.what == MSG_EMPTY_TOUCH_ACTION) {
        LogUtils.v(
            TAG, "handleMessage: MSG_EMPTY_TOUCH_ACTION, HOVER_ENTER, touchedFocusableNode=null");
        parent.dispatchTouchExplorationAction(
            new TouchExplorationAction(
                TouchExplorationAction.HOVER_ENTER, /* touchedFocusableNode= */ null),
            (EventId) msg.obj);
      } else if (msg.what == MSG_TOUCH_END_ACTION) {
        handleTouchEndAction();
      }
    }

    void postDelayEmptyTouchAction(EventId eventId) {
      sendMessageDelayed(
          obtainMessage(MSG_EMPTY_TOUCH_ACTION, eventId), ConfigVelocidade.toqueAreaVaziaMs());
    }

    void cancelPendingEmptyTouchAction(boolean dispatchPendingActionImmediately) {
      boolean shouldDispatchEmptyTouchAction =
          dispatchPendingActionImmediately && hasMessages(MSG_EMPTY_TOUCH_ACTION);
      removeMessages(MSG_EMPTY_TOUCH_ACTION);
      if (shouldDispatchEmptyTouchAction) {
        LogUtils.v(
            TAG,
            "cancelPendingEmptyTouchAction: shouldDispatchEmptyTouchAction, HOVER_ENTER,"
                + " touchedFocusableNode=null");
        getParent()
            .dispatchTouchExplorationAction(
                new TouchExplorationAction(
                    TouchExplorationAction.HOVER_ENTER, /* touchedFocusableNode= */ null),
                /* eventId= */ null);
      }
    }

    void postDelayTouchEndAction(EventId eventId) {
      touchEndEventId = eventId;
      sendMessageDelayed(obtainMessage(MSG_TOUCH_END_ACTION), ConfigVelocidade.fimDoToqueMs());
    }

    void executePendingTouchEndAction() {
      if (hasMessages(MSG_TOUCH_END_ACTION)) {
        removeMessages(MSG_TOUCH_END_ACTION);
        handleTouchEndAction();
      }
    }

    private void handleTouchEndAction() {
      TouchExplorationInterpreter parent = getParent();
      if (parent == null || touchEndEventId == null) {
        return;
      }

      boolean handled = parent.handleTouchInteractionEndEvent((touchEndEventId));
      if (handled) {
        parent.setInputTouchMode();
      }
      touchEndEventId = null;
    }
  }
}
