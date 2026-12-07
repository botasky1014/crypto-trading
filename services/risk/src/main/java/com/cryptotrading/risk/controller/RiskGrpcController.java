package com.cryptotrading.risk.controller;

import com.cryptotrading.api.risk.CheckRequest;
import com.cryptotrading.api.risk.CheckResponse;
import com.cryptotrading.api.risk.RiskServiceGrpc;
import com.cryptotrading.risk.converter.CheckRequestConverter;
import com.cryptotrading.risk.model.dto.OrderCheck;
import com.cryptotrading.risk.service.DeadlineExceededException;
import com.cryptotrading.risk.service.RiskCheckService;
import io.grpc.Context;
import io.grpc.Deadline;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import org.springframework.grpc.server.service.GrpcService;

/**
 * gRPC endpoint {@code crypto.risk.RiskService} (design.md 5.5). The caller's deadline arrives with the call
 * (gRPC propagates it in the {@code grpc-timeout} header) and is checked before every rule; a call that is
 * already cancelled or expired gets {@code DEADLINE_EXCEEDED} / {@code CANCELLED} without further work.
 */
@GrpcService
public class RiskGrpcController extends RiskServiceGrpc.RiskServiceImplBase {

    private final RiskCheckService riskCheck;
    private final CheckRequestConverter converter;

    public RiskGrpcController(RiskCheckService riskCheck, CheckRequestConverter converter) {
        this.riskCheck = riskCheck;
        this.converter = converter;
    }

    @Override
    public void check(CheckRequest request, StreamObserver<CheckResponse> responseObserver) {
        Context context = Context.current();
        OrderCheck order;
        try {
            order = converter.toOrderCheck(request);
        } catch (IllegalArgumentException e) {
            responseObserver.onError(
                    Status.INVALID_ARGUMENT.withDescription(e.getMessage()).asRuntimeException());
            return;
        }
        try {
            CheckResponse response = converter.toResponse(riskCheck.check(order, () -> expired(context)));
            responseObserver.onNext(response);
            responseObserver.onCompleted();
        } catch (DeadlineExceededException e) {
            Status status =
                    context.isCancelled() && !deadlinePassed(context) ? Status.CANCELLED : Status.DEADLINE_EXCEEDED;
            responseObserver.onError(status.withDescription(e.getMessage()).asRuntimeException());
        }
    }

    private static boolean expired(Context context) {
        return context.isCancelled() || deadlinePassed(context);
    }

    private static boolean deadlinePassed(Context context) {
        Deadline deadline = context.getDeadline();
        return deadline != null && deadline.isExpired();
    }
}
