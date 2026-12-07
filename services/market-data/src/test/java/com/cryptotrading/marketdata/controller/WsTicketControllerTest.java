package com.cryptotrading.marketdata.controller;

import static org.mockito.BDDMockito.given;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cryptotrading.marketdata.model.dto.WsTicketResponse;
import com.cryptotrading.marketdata.service.WsTicketService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(WsTicketController.class)
@TestPropertySource(locations = "classpath:no-nacos.properties")
class WsTicketControllerTest {

    @Autowired
    MockMvc mockMvc;

    @MockitoBean
    WsTicketService tickets;

    @Test
    void issuesATicketForTheUserOfTheToken() throws Exception {
        given(tickets.issue("user-1")).willReturn(new WsTicketResponse("abc", 30));

        mockMvc.perform(post("/api/ws-ticket").with(jwt().jwt(token -> token.subject("user-1"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ticket").value("abc"))
                .andExpect(jsonPath("$.expiresIn").value(30));
    }

    @Test
    void requiresAToken() throws Exception {
        mockMvc.perform(post("/api/ws-ticket")).andExpect(status().isUnauthorized());
    }
}
