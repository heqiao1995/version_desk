package com.autopack.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import static com.autopack.service.GatewayModel.*;

/** The file gateway interface lists of the interface summary page, one {@link GatewayBook} per module (FILEGD, FILEGO). */
@Service
public class GatewayListService {
    private final Map<String,GatewayBook> books=new LinkedHashMap<>();

    public GatewayListService(@Value("${autopack.workstation-directory:./data/workstation}") String directory,ObjectMapper mapper) throws IOException {
        Path root=Paths.get(directory).toAbsolutePath().normalize().resolve("gateway");
        for(String module:GatewayBook.MODULES.keySet())books.put(module,new GatewayBook(root.resolve(module),module,mapper));
    }
    public static boolean isGateway(String module){return GatewayBook.MODULES.containsKey(module);}
    private GatewayBook book(String module){GatewayBook book=books.get(module);if(book==null)throw new IllegalArgumentException("产品模块无效，文件网关只有 FILEGD、FILEGO");return book;}

    public GatewayState list(String module){return book(module).list();}
    public Preview preview(String module,String name,byte[] bytes){return book(module).preview(name,bytes);}
    public GatewayState confirm(String module,String token,long revision) throws IOException {return book(module).confirm(token,revision);}
    public GatewayState edit(String module,long revision,List<Edit> edits) throws IOException {return book(module).edit(revision,edits);}
    public byte[] source(String module,String id) throws IOException {return book(module).source(id);}
    public String sourceName(String module,String id){return book(module).sourceName(id);}
}
