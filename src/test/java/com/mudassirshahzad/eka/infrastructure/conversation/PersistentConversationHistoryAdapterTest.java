package com.mudassirshahzad.eka.infrastructure.conversation;

import com.mudassirshahzad.eka.domain.conversation.ConversationId;
import com.mudassirshahzad.eka.domain.conversation.ConversationRepository;
import com.mudassirshahzad.eka.domain.conversation.Message;
import com.mudassirshahzad.eka.domain.shared.TenantId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PersistentConversationHistoryAdapterTest {

    @Mock
    private ConversationRepository conversationRepository;

    private final TenantId tenantId = TenantId.generate();

    private PersistentConversationHistoryAdapter adapter() {
        return new PersistentConversationHistoryAdapter(conversationRepository);
    }

    @Test
    void constructor_throwsOnNullRepository() {
        assertThatNullPointerException()
                .isThrownBy(() -> new PersistentConversationHistoryAdapter(null))
                .withMessageContaining("conversationRepository");
    }

    @Test
    void getRecentMessages_throwsOnNullConversationId() {
        assertThatNullPointerException()
                .isThrownBy(() -> adapter().getRecentMessages(null, tenantId, 5))
                .withMessageContaining("conversationId");
    }

    @Test
    void getRecentMessages_throwsOnNullTenantId() {
        ConversationId id = ConversationId.generate();
        assertThatNullPointerException()
                .isThrownBy(() -> adapter().getRecentMessages(id, null, 5))
                .withMessageContaining("tenantId");
    }

    @Test
    void getRecentMessages_throwsOnNegativeMaxMessages() {
        ConversationId id = ConversationId.generate();
        assertThatIllegalArgumentException()
                .isThrownBy(() -> adapter().getRecentMessages(id, tenantId, -1))
                .withMessageContaining("maxMessages");
    }

    @Test
    void getRecentMessages_zeroMaxMessages_returnsEmptyWithoutQueryingRepository() {
        ConversationId id = ConversationId.generate();

        List<Message> result = adapter().getRecentMessages(id, tenantId, 0);

        assertThat(result).isEmpty();
        verify(conversationRepository, never()).findRecentMessages(any(), any(), anyInt());
    }

    @Test
    void getRecentMessages_delegatesToBoundedRepositoryQuery() {
        ConversationId id = ConversationId.generate();
        Message m1 = Message.userMessage("second");
        Message m2 = Message.assistantMessage("third", List.of(), null);
        when(conversationRepository.findRecentMessages(id, tenantId, 2)).thenReturn(List.of(m1, m2));

        List<Message> result = adapter().getRecentMessages(id, tenantId, 2);

        assertThat(result).containsExactly(m1, m2);
        verify(conversationRepository).findRecentMessages(id, tenantId, 2);
        verify(conversationRepository, never()).findById(any());
    }
}
