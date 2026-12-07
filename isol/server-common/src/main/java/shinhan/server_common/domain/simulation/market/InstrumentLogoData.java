package shinhan.server_common.domain.simulation.market;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Optional;

interface InstrumentLogoData {
    int MAX_IMAGE_BYTES = 128 * 1024;

    Optional<byte[]> logo(String id);

    static boolean isPng(byte[] body) {
        byte[] ihdr = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10, 0, 0, 0, 13, 'I', 'H', 'D', 'R'};
        if (body.length < 33 || body.length > MAX_IMAGE_BYTES
                || !Arrays.equals(body, 0, ihdr.length, ihdr, 0, ihdr.length)) {
            return false;
        }
        ByteBuffer dimensions = ByteBuffer.wrap(body, ihdr.length, 8);
        int width = dimensions.getInt();
        int height = dimensions.getInt();
        return width > 0 && width <= 1024 && height > 0 && height <= 1024;
    }
}
