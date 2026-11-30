package com.kriyven.messaging;

import com.kriyven.messaging.OutboxService.Channel;
import com.kriyven.messaging.OutboxService.Message;
import java.util.Set;

/** Delivers one outbound message. Implementations are selected by configuration (log, smtp, twilio). */
public interface MessageSender {

    String provider();

    Set<Channel> channels();

    void send(Message message) throws Exception;
}
