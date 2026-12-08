package cb;
import java.io.IOException;
import javax.servlet.http.*;
public class FormatHelperTainted extends HttpServlet {
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        Runtime.getRuntime().exec(FormatHelper.label(req.getParameter("h")));
        resp.setHeader("x", FormatHelper.fmt("%s", req.getParameter("f")));
    }
}
