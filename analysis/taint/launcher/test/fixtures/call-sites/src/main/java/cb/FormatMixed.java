package cb;
import java.io.IOException;
import java.text.MessageFormat;
import javax.servlet.http.*;
public class FormatMixed extends HttpServlet {
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String tainted = String.format("%s", req.getParameter("q"));
        String constant = String.format("id %s", "x");
        Runtime.getRuntime().exec(constant);
        Runtime.getRuntime().exec(tainted);
        String mt = MessageFormat.format("{0}", req.getParameter("m"));
        String mc = MessageFormat.format("id {0}", "y");
        Runtime.getRuntime().exec(mc);
        Runtime.getRuntime().exec(mt);
    }
}
