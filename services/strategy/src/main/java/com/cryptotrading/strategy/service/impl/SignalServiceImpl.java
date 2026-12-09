package com.cryptotrading.strategy.service.impl;

import com.cryptotrading.strategy.mapper.SignalMapper;
import com.cryptotrading.strategy.model.dto.RunningInstance;
import com.cryptotrading.strategy.model.dto.SignalDraft;
import com.cryptotrading.strategy.model.entity.Signal;
import com.cryptotrading.strategy.service.SignalService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class SignalServiceImpl implements SignalService {

    private static final Logger log = LoggerFactory.getLogger(SignalServiceImpl.class);

    private final SignalMapper signals;

    public SignalServiceImpl(SignalMapper signals) {
        this.signals = signals;
    }

    @Override
    public boolean record(RunningInstance instance, String id, SignalDraft draft) {
        Signal signal = new Signal();
        signal.setId(id);
        signal.setInstanceId(instance.id());
        signal.setUserId(instance.userId());
        signal.setSymbol(instance.symbol());
        signal.setAction(draft.action());
        signal.setSide(draft.side());
        signal.setOrderType(draft.orderType());
        signal.setQty(draft.qty());
        signal.setNotional(draft.notional());
        signal.setLimitPrice(draft.limitPrice());
        signal.setReason(draft.reason());
        signal.setTriggeredAt(draft.triggeredAt());
        boolean inserted = signals.insertIfAbsent(signal) == 1;
        if (inserted) {
            log.info(
                    "Signal {} of strategy instance {}: {} at {} ({})",
                    id,
                    instance.id(),
                    draft.action(),
                    draft.triggeredAt(),
                    draft.reason());
        }
        return inserted;
    }
}
