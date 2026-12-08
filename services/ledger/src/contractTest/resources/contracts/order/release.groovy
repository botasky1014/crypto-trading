package contracts.order

import org.springframework.cloud.contract.spec.Contract

// order releases what is still frozen (final state, saga compensation); idempotent.
Contract.make {
    name 'release'
    description 'Releasing a freeze: 204'
    request {
        method DELETE()
        url '/internal/freezes/2001'
    }
    response {
        status NO_CONTENT()
    }
}
