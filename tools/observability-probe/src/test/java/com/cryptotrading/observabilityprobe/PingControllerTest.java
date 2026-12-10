package com.cryptotrading.observabilityprobe;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cryptotrading.observabilityprobe.controller.PingController;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(PingController.class)
class PingControllerTest {

    @Autowired
    MockMvc mvc;

    @Test
    void answersPong() throws Exception {
        mvc.perform(get("/ping").param("delayMs", "1"))
                .andExpect(status().isOk())
                .andExpect(content().string("pong"));
    }
}
