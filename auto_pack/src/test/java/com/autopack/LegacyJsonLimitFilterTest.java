package com.autopack;

import com.autopack.config.LegacyJsonLimitFilter;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.*;
import static org.junit.jupiter.api.Assertions.*;

/** Legacy Base64 endpoints are bounded before Jackson buffers the body. */
class LegacyJsonLimitFilterTest {
    private MockHttpServletResponse run(String uri,long length) throws Exception {
        MockHttpServletRequest request=new MockHttpServletRequest("POST",uri){
            @Override public long getContentLengthLong(){return length;}
            @Override public int getContentLength(){return (int)Math.min(Integer.MAX_VALUE,length);}
        };
        MockHttpServletResponse response=new MockHttpServletResponse();MockFilterChain chain=new MockFilterChain();
        new LegacyJsonLimitFilter().doFilter(request,response,chain);
        if(chain.getRequest()!=null)response.setStatus(299);
        return response;
    }
    @Test void rejectsOversizedOrUnknownLengthBodiesOnLegacyEndpointsOnly() throws Exception {
        MockHttpServletResponse large=run("/api/pack/execute",LegacyJsonLimitFilter.MAX_BYTES+1);
        assertEquals(413,large.getStatus());assertTrue(large.getContentAsString().contains("50 MB"));
        assertEquals(413,run("/api/tsf/pack",LegacyJsonLimitFilter.MAX_BYTES+1).getStatus());
        assertEquals(411,run("/api/tsf/pack",-1).getStatus());
        assertEquals(299,run("/api/pack/execute",LegacyJsonLimitFilter.MAX_BYTES).getStatus());
        assertEquals(299,run("/api/release/prepare",LegacyJsonLimitFilter.MAX_BYTES+1).getStatus());
    }
}
