import java.awt.*;
import javax.swing.*;
import javax.swing.event.*;

public class GUI extends JFrame{
    
    JSlider shooterSlider, climberSlider;
    JLabel shooterLabel, climberLabel;
    JPanel GUIpanel, sliders, labels;
    JPanel shooterPanel, climberPanel;

    
    public GUI(){

        
        

        shooterSlider = new JSlider(JSlider.VERTICAL, 0, 5000, 0);
        shooterLabel = new JLabel("RPM: 0");
        climberSlider = new JSlider(JSlider.VERTICAL, 0, 100, 0);
        climberLabel = new JLabel("Extension: 0%");
        event e = new event();
        shooterSlider.addChangeListener(e);
        climberSlider.addChangeListener(e);

        GUIpanel = new JPanel();
        GUIpanel.setBackground(Color.WHITE);

        Container pane = this.getContentPane();
        pane.setLayout(new GridLayout(1, 3, 3, 3));

        sliders = new JPanel();
        labels = new JPanel();
        shooterPanel = new JPanel();
        climberPanel = new JPanel();

        shooterPanel.setLayout(new BorderLayout());
        climberPanel.setLayout(new BorderLayout());


        shooterPanel.add(shooterSlider, BorderLayout.CENTER);
        shooterPanel.add(shooterLabel, BorderLayout.SOUTH);

        climberPanel.add(climberSlider, BorderLayout.CENTER);
        climberPanel.add(climberLabel, BorderLayout.SOUTH);
        sliders.setLayout(new GridLayout(1, 2, 5, 5));
        sliders.add(shooterPanel);
        sliders.add(climberPanel);
        
        pane.add(sliders);
        pane.add(labels);
        pane.add(GUIpanel);

        

        

    }

    public class event implements ChangeListener {
        public void stateChanged(ChangeEvent e) {
            int s = shooterSlider.getValue();
            int c = climberSlider.getValue();

            shooterLabel.setText("RPM: " + s);
            climberLabel.setText("Extension: " + c + "%");

        }
    }

    public static void main(String[] args) {
        GUI gui = new GUI();
        gui.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        gui.setTitle("Shooter and Climber");
        gui.setSize(300,300);
        gui.setVisible(true);
    }

}