package com.example.lancerpick.order.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.lancerpick.order.dto.OrderDetailResponse.CancellationRequest;
import com.example.lancerpick.order.dto.OrderDetailResponse.Review;
import com.example.lancerpick.order.dto.OrderDetailResponse.RevisionRequest;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class OrderAllowedActionsTests {
    @Test
    void unknownPolicyExposesNoActions() {
        for (String state :
                new String[] {"REQUESTED", "AWAITING_PAYMENT", "IN_PROGRESS", "AWAITING_CONFIRMATION", "COMPLETED"}) {
            for (boolean buyer : new boolean[] {true, false}) {
                assertThat(OrderAllowedActions.actions("UNKNOWN", state, buyer, null, List.of(), null))
                        .isEmpty();
            }
        }
    }

    /** 계약 주문은 선금 전 수락·거절·취소만 연결돼 있고, 결제·납품 등 기존 명령은 노출하지 않는다. */
    @ParameterizedTest
    @CsvSource({
        "REQUESTED,true,CANCEL",
        "REQUESTED,false,ACCEPT REJECT",
        "AWAITING_CONTRACT,true,CANCEL",
        "AWAITING_CONTRACT,false,CANCEL",
        "AWAITING_PAYMENT,true,CANCEL",
        "AWAITING_PAYMENT,false,CANCEL",
        "IN_PROGRESS,true,''",
        "IN_PROGRESS,false,''",
        "AWAITING_CONFIRMATION,true,''",
        "AWAITING_BALANCE,true,''",
        "COMPLETED,true,''",
        "TERMINATED,false,''",
        "CANCELLED,true,''"
    })
    void contractPolicyExposesOnlyPreDepositActions(String state, boolean buyer, String expected) {
        assertThat(OrderAllowedActions.actions("CONTRACT_V2", state, buyer, null, List.of(), null))
                .containsExactly(expected.isEmpty() ? new String[0] : expected.split(" "));
    }

    @ParameterizedTest
    @CsvSource({
        "REQUESTED,true,CANCEL",
        "REQUESTED,false,ACCEPT REJECT",
        "AWAITING_PAYMENT,true,PAY CANCEL",
        "AWAITING_PAYMENT,false,CANCEL",
        "IN_PROGRESS,true,REQUEST_CANCELLATION",
        "IN_PROGRESS,false,CANCEL DELIVER",
        "AWAITING_CONFIRMATION,true,REQUEST_CANCELLATION CONFIRM REQUEST_REVISION",
        "AWAITING_CONFIRMATION,false,CANCEL",
        "REVISION_IN_PROGRESS,true,REQUEST_CANCELLATION",
        "REVISION_IN_PROGRESS,false,CANCEL DELIVER",
        "COMPLETED,true,WRITE_REVIEW",
        "COMPLETED,false,''",
        "REJECTED,true,''",
        "REJECTED,false,''",
        "CANCELLED,true,''",
        "CANCELLED,false,''"
    })
    void derivesActionsFromParticipantAndCurrentState(String state, boolean buyer, String expected) {
        assertThat(OrderAllowedActions.actions("LEGACY_V1", state, buyer, null, List.of(), null))
                .containsExactlyInAnyOrder(expected.isEmpty() ? new String[0] : expected.split(" "));
    }

    @Test
    void pendingCancellationBlocksDeliveryConfirmationAndRevisionButAllowsResolutionOrDirectCancel() {
        var pending = List.of(new CancellationRequest("1", "2", "key", "reason", "PENDING", null, null, null, null));
        for (String state : List.of("IN_PROGRESS", "AWAITING_CONFIRMATION", "REVISION_IN_PROGRESS")) {
            assertThat(OrderAllowedActions.actions("LEGACY_V1", state, true, null, pending, null))
                    .containsExactly("WITHDRAW_CANCELLATION");
            assertThat(OrderAllowedActions.actions("LEGACY_V1", state, false, null, pending, null))
                    .containsExactlyInAnyOrder("CANCEL", "APPROVE_CANCELLATION", "REJECT_CANCELLATION");
        }
    }

    @Test
    void revisionAndReviewCannotBeRequestedTwice() {
        var revision = new RevisionRequest("1", "2", "reason", null, null);
        assertThat(OrderAllowedActions.actions("LEGACY_V1", "AWAITING_CONFIRMATION", true, revision, List.of(), null))
                .containsExactlyInAnyOrder("REQUEST_CANCELLATION", "CONFIRM");
        var review = new Review("1", "2", "buyer", 5, null, null, java.util.List.of());
        assertThat(OrderAllowedActions.actions("LEGACY_V1", "COMPLETED", true, null, List.of(), review))
                .isEmpty();
    }

    /** V3는 결제 뒤 V1과 같은 표를 쓰되 판매자의 직접 취소만 없다(구매자 취소 요청 승인으로만 환불). */
    @ParameterizedTest
    @CsvSource({
        "AWAITING_PAYMENT,true,false,PAY CANCEL,PAY CANCEL",
        "AWAITING_PAYMENT,false,false,CANCEL,CANCEL",
        "REQUESTED,false,false,ACCEPT REJECT,ACCEPT REJECT",
        "IN_PROGRESS,false,false,CANCEL DELIVER,DELIVER",
        "IN_PROGRESS,false,true,CANCEL APPROVE_CANCELLATION REJECT_CANCELLATION,APPROVE_CANCELLATION REJECT_CANCELLATION",
        "AWAITING_CONFIRMATION,false,false,CANCEL,''",
        "REVISION_IN_PROGRESS,false,false,CANCEL DELIVER,DELIVER",
        "IN_PROGRESS,true,false,REQUEST_CANCELLATION,REQUEST_CANCELLATION",
        "IN_PROGRESS,true,true,WITHDRAW_CANCELLATION,WITHDRAW_CANCELLATION",
        "AWAITING_CONFIRMATION,true,false,REQUEST_CANCELLATION CONFIRM REQUEST_REVISION,REQUEST_CANCELLATION CONFIRM REQUEST_REVISION",
        "COMPLETED,true,false,WRITE_REVIEW,WRITE_REVIEW",
        "COMPLETED,false,false,'',''",
        "CANCELLED,true,false,'',''"
    })
    void v3UsesV1PaidActionsWithoutSellerDirectCancel(
            String status, boolean buyer, boolean pending, String v1Expected, String v3Expected) {
        var cancellations = pending
                ? List.of(new CancellationRequest("1", "2", "k", "r", "PENDING", null, null, null, null))
                : List.<CancellationRequest>of();
        assertThat(OrderAllowedActions.actions("LEGACY_V1", status, buyer, null, cancellations, null))
                .isEqualTo(split(v1Expected));
        assertThat(OrderAllowedActions.actions("CONTRACT_V3", status, buyer, null, cancellations, null))
                .isEqualTo(split(v3Expected));
    }

    private static List<String> split(String value) {
        return value.isBlank() ? List.of() : List.of(value.split(" "));
    }
}
