package tech.inyon.hub;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Bounded SSE framing. Decode after a full line, including UTF-8 split across network reads. */
final class EventStreamParser {
    private static final int MAX_EVENT=2*1024*1024;
    private final ByteArrayOutputStream line=new ByteArrayOutputStream();
    private final StringBuilder data=new StringBuilder();
    private int eventBytes;
    List<String> read(ByteBuffer input) {
        List<String> events=new ArrayList<>();
        while(input.hasRemaining()) {
            byte b=input.get();
            if(++eventBytes>MAX_EVENT)throw new IllegalArgumentException("Event exceeds size limit");
            if(b!='\n'){line.write(b);continue;}
            String value=new String(line.toByteArray(),StandardCharsets.UTF_8);line.reset();
            if(value.endsWith("\r"))value=value.substring(0,value.length()-1);
            if(value.isEmpty()) {
                if(data.length()>0){data.setLength(data.length()-1);events.add(data.toString());data.setLength(0);}
                eventBytes=0;
            } else if(value.equals("data")||value.startsWith("data:")) {
                String part=value.length()>4?value.substring(5):"";
                if(part.startsWith(" "))part=part.substring(1);
                data.append(part).append('\n');
            }
        }
        return events;
    }
}
