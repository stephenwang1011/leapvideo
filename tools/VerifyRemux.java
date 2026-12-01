import com.leapvideo.player.H264Remuxer;
import java.io.File;

public class VerifyRemux {
    public static void main(String[] args) throws Exception {
        int count=H264Remuxer.wrap(new File(args[0]),new File(args[1]),25);
        if(count!=4425) throw new AssertionError("Expected 4425 frames, got "+count);
        System.out.println("PASS: "+count+" AVC samples remuxed at 25 fps");
    }
}
