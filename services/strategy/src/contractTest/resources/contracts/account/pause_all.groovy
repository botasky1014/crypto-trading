package contracts.account

import org.springframework.cloud.contract.spec.Contract

// The reset's PAUSE_STRATEGIES step (design.md 5.1.2, P7-T09): pauses every running instance of the user; repeated
// calls are fine (the second pauses nothing).
Contract.make {
    name 'pause_all'
    description 'Pauses the running strategy instances of a user'
    request {
        method POST()
        url '/internal/users/user-1/pause-all'
    }
    response {
        status OK()
        headers {
            contentType(applicationJson())
        }
        body(paused: 2)
    }
}
